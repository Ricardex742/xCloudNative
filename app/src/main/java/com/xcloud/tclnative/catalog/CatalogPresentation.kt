package com.xcloud.tclnative.catalog

import com.xcloud.tclnative.signaling.GameTitle
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** Immutable inputs captured on Main; all catalog-sized work runs on the catalog worker. */
internal data class CatalogInput(
    val games: List<GameTitle>,
    val galleries: Map<OfficialGalleryKind, OfficialGallery?>,
    val bindings: Map<String, GameTitle>,
    val legacyProducts: Set<String>?,
    val legacyTitles: Set<String>,
    val tab: LibraryTab,
    val favorites: Set<String>,
    val added: List<String>?,
    val recent: List<String>?,
    val query: String,
    val ownershipFilter: OwnershipFilter=OwnershipFilter.ALL,
    val ownership: Map<String,Ownership> = emptyMap(),
    val limit: Int? = null,
    val genre: CatalogGenre? = null,
    val touchOnly: Boolean = false
)

internal data class CatalogPresentation(
    val cards: List<CatalogCard>,
    val positions: Map<String, Int>,
    val subscription: String?,
    val gamePassProducts: Set<String>?,
    val purchaseProducts: Set<String>,
    val genres: Set<CatalogGenre> = emptySet(),
    val alphabetPositions: Map<Char, Int> = emptyMap()
) {
    companion object {
        fun build(input: CatalogInput): CatalogPresentation = CatalogPresentationEngine().build(input)
    }
}

/** One account/view worker owns this index. Tab/search/license changes reuse the immutable artwork joins. */
internal class CatalogPresentationEngine {
    private var data: IndexedCatalog?=null
    fun build(input: CatalogInput): CatalogPresentation {
        val catalog=data?.takeIf { it.matches(input) } ?: IndexedCatalog(input).also { data=it }
        val search=CatalogQuery(input.query)
        fun ownership(card: CatalogCard) = input.ownership[card.ownershipProductId()] ?: Ownership.UNKNOWN
        val eligible=catalog.select(input).asSequence().filter { card ->
            search.matches(card) &&
                (input.ownershipFilter == OwnershipFilter.ALL || input.ownershipFilter.accepts(ownership(card))) &&
                (!input.tab.hasBrowseTools || input.genre == null || input.genre in card.genres) &&
                (!input.touchOnly || catalog.inTouchGallery(card))
        }
        val matching = if (input.tab == LibraryTab.PURCHASED) {
            val groups = eligible.groupBy(::ownership)
            Ownership.entries.asSequence().flatMap { status ->
                groups[status].orEmpty().asSequence().map {
                    if (status == Ownership.OWNED) it.copy(purchased = true) else it
                }
            }
        } else eligible
        val visible=(input.limit?.let(matching::take) ?: matching).toList()
        val alphabet = if (input.tab.hasBrowseTools && input.limit == null) sortedMapOf<Char, Int>().apply {
            val initials = catalog.browse(input.tab).initials
            visible.forEachIndexed { index, card ->
                val initial = initials.getValue(card.key)
                if (initial !in this) put(initial, index)
            }
        } else emptyMap()
        return CatalogPresentation(visible,visible.withIndex().associate { it.value.key to it.index },catalog.subscription,
            catalog.products,catalog.purchaseProducts,
            if (input.tab.hasBrowseTools) catalog.browse(input.tab).genres else emptySet(),alphabet)
    }
    private class IndexedCatalog(private val source: CatalogInput) {
        val products=if(source.galleries.containsKey(OfficialGalleryKind.GAME_PASS))
            source.galleries[OfficialGalleryKind.GAME_PASS]?.products?.map { it.productId }?.toSet()
            else source.legacyProducts?.map(GamePassCatalog::productKey)?.toSet()
        private val membership=products ?: emptySet()
        private val titles=source.legacyTitles.map(GamePassCatalog::productKey).toSet()
        private val games=source.games.map { game ->
            val member=GamePassCatalog.contains(game,membership,titles)
            if(game.gamePass==member) game else game.copy(gamePass=member)
        }
        val subscription=XboxProfile.subscription(source.games.flatMap { it.userSubscriptions+it.userPrograms })
            ?: "FREE".takeIf {
                source.games.none { it.userSubscriptions.isNotEmpty() } && source.games.any { game ->
                    (game.freeToPlay && game.noTitleSubscription) || game.userPrograms.any { program ->
                        program.equals("F2P", ignoreCase = true) || program.equals("FreeToPlay", ignoreCase = true)
                    }
                }
            }
        private val index by lazy(LazyThreadSafetyMode.NONE) { CloudTitleIndex(games) }
        private val touchProducts=source.galleries[OfficialGalleryKind.TOUCH]?.products.orEmpty()
            .mapTo(hashSetOf()) { it.productId }
        fun inTouchGallery(card: CatalogCard): Boolean = card.product?.productId in touchProducts ||
            card.game?.productId?.let(GamePassCatalog::productKey) in touchProducts
        private fun addTouchBadge(card: CatalogCard): CatalogCard =
            if (!card.touchCompatible && inTouchGallery(card)) card.copy(touchCompatible = true) else card
        // Sorting, normalization and license ordering are paid for only by the tabs that
        // need them. A saved session can reopen Recent repeatedly as artwork batches arrive.
        private val galleries = source.galleries.mapNotNull { (kind, gallery) -> gallery?.let {
            kind to OfficialGalleryCards.matching(it,index,source.bindings,membership,"").map(::addTouchBadge).toList()
        } }.toMap()
        val purchaseProducts = galleries[OfficialGalleryKind.PURCHASED].orEmpty()
            .mapNotNullTo(linkedSetOf(), CatalogCard::ownershipProductId)
        private val purchased by lazy(LazyThreadSafetyMode.NONE) {
            sortByEnglishTitle(galleries[OfficialGalleryKind.PURCHASED].orEmpty().asSequence())
        }
        private val official by lazy(LazyThreadSafetyMode.NONE) { galleries.values.flatten().distinctBy { it.key } }
        private val byProduct by lazy(LazyThreadSafetyMode.NONE) { official.associateBy { it.product!!.productId } }
        private val byTitle by lazy(LazyThreadSafetyMode.NONE) {
            official.filter { it.game!=null }.groupBy { GamePassCatalog.productKey(it.game!!.titleId) }
        }
        private val byId by lazy(LazyThreadSafetyMode.NONE) { games.associateBy { it.titleId } }
        private val nativeCards = HashMap<String, CatalogCard>()
        private fun nativeCard(title: GameTitle): CatalogCard = nativeCards.getOrPut(title.titleId) {
            val game=byId.getValue(title.titleId)
            val direct=game.productId?.let { byProduct[GamePassCatalog.productKey(it)] }
                ?.takeIf { it.game?.titleId?.equals(game.titleId,true)==true }
            val alias=direct ?: byTitle[GamePassCatalog.productKey(game.titleId)]?.singleOrNull()
            addTouchBadge(CatalogCard(game,alias?.product,alias?.gamePass ?: game.gamePass,nativeIdentity=true))
        }
        private fun allCards(): List<CatalogCard> {
            val selected = games.map(::nativeCard)
            val represented = selected.mapNotNullTo(hashSetOf()) { it.product?.productId }
            // Preserve gallery precedence and the previous order of ties when sorting by name.
            val extra = galleries.asSequence().flatMap { (kind, cards) ->
                val remaining = cards.asSequence().filter { it.product!!.productId !in represented }
                if (kind == OfficialGalleryKind.PURCHASED) sortByEnglishTitle(remaining).asSequence() else remaining
            }.distinctBy { it.key }
            return selected + extra
        }
        class Browse(val cards: List<CatalogCard>, val initials: Map<String, Char>) {
            val genres = cards.flatMapTo(linkedSetOf()) { it.genres }
        }
        private val tabs = mutableMapOf<LibraryTab, Browse>()
        fun browse(tab: LibraryTab): Browse = tabs.getOrPut(tab) {
            when (tab) {
                LibraryTab.ALL -> sortForBrowse(allCards())
                LibraryTab.GAME_PASS -> sortForBrowse(galleries[OfficialGalleryKind.GAME_PASS]
                    ?: games.filter { it.gamePass }.map(::nativeCard))
                LibraryTab.PURCHASED -> Browse(purchased, purchased.associate {
                    it.key to initial(normalizedTitle(it.englishSortName))
                })
                else -> error("No browse index for this tab")
            }
        }

        fun matches(input: CatalogInput)=source.games===input.games && source.galleries==input.galleries &&
            source.bindings==input.bindings && source.legacyTitles==input.legacyTitles &&
            (OfficialGalleryKind.GAME_PASS in source.galleries || source.legacyProducts==input.legacyProducts)
        fun select(input: CatalogInput): List<CatalogCard> {
            if (input.tab.hasBrowseTools) return browse(input.tab).cards
            return GameLibrary.select(games,input.tab,input.favorites,emptyMap(),null,input.added,"",titles,input.recent)
                .map(::nativeCard)
        }
        private fun normalizedTitle(title: String) = Normalizer.normalize(title.trim(), Normalizer.Form.NFD)
            .filterNot { it.category == CharCategory.NON_SPACING_MARK }.lowercase(Locale.ROOT)

        private fun initial(title: String) =
            title.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.takeIf { it in 'A'..'Z' } ?: '#'

        private fun sortForBrowse(cards: List<CatalogCard>): Browse {
            val sorted = cards.map { card ->
                val name = normalizedTitle(card.name)
                Triple(initial(name), name, card)
            }.sortedWith { left, right ->
                val order = left.first.compareTo(right.first)
                if (order != 0) order else left.second.compareTo(right.second)
            }
            return Browse(sorted.map { it.third }, sorted.associate { it.third.key to it.first })
        }

        private fun sortByEnglishTitle(cards: Sequence<CatalogCard>): List<CatalogCard> {
            val alphabet = Collator.getInstance(Locale.US).apply { strength = Collator.PRIMARY }
            return cards.map { card ->
                alphabet.getCollationKey(card.englishSortName) to card
            }.sortedWith(compareBy { (key, _) -> key })
                .map { (_, card) -> card }.toList()
        }
    }
}

/** Reorders replace a stable-ID snapshot once, avoiding quadratic move detection/dispatch. */
internal data class CatalogChanges(val replace: Boolean, val ranges: List<IntRange>) {
    companion object {
        fun between(before: List<CatalogCard>, next: List<CatalogCard>): CatalogChanges {
            if (before.size != next.size || before.indices.any { before[it].key != next[it].key })
                return CatalogChanges(true, emptyList())
            val ranges = mutableListOf<IntRange>()
            var start = -1
            for (index in next.indices) {
                if (before[index] != next[index]) {
                    if (start == -1) start = index
                } else if (start != -1) { ranges.add(start until index); start = -1 }
            }
            if (start != -1) ranges.add(start until next.size)
            // Bound RecyclerView notification work even for fragmented metadata batches.
            return CatalogChanges(false, if (ranges.size > 32) listOf(next.indices) else ranges)
        }
    }
}
