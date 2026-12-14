package ru.oprawa.kinozal

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon

private val RailBg = Color(0xff101113)

@Composable
internal fun Glyph(page: Page, tint: Color) {
    val icon = when(page) {
        Page.SEARCH -> Icons.Outlined.Search
        Page.HOME -> Icons.Outlined.Home
        Page.ACCOUNT -> Icons.Outlined.AccountCircle
        Page.SETTINGS -> Icons.Outlined.Settings
        Page.TEST -> if (BuildConfig.DEBUG) Icons.Outlined.PlayArrow else return
        else -> null
    }
    if(icon != null) Icon(icon,page.title,Modifier.size(23.dp),tint=tint)
    else Canvas(Modifier.size(19.dp)) {
        val w = size.width
        val s = w * .074f
        fun bar(x: Float,y: Float, x2: Float,y2: Float) = drawLine(tint,Offset(w*x,w*y),Offset(w*x2,w*y2),s,StrokeCap.Round)
        when(page) {
            Page.SUBS -> {
                drawRoundRect(tint,Offset(s,s*1.6f),Size(w-2*s,w*.63f),CornerRadius(3f),Stroke(s))
                drawPath(Path().apply { moveTo(w*.43f,w*.27f); lineTo(w*.68f,w*.435f); lineTo(w*.43f,w*.59f); close() },tint)
                bar(.3f,.93f,.7f,.93f)
            }
            Page.LIBRARY -> {
                listOf(.12f,.32f,.52f).forEach { bar(it,.14f,it,.88f) }
                bar(.7f,.2f,.9f,.85f)
            }
            else -> {
                drawRoundRect(tint,Offset(s,w*.3f),Size(w-2*s,w*.6f),CornerRadius(4f),Stroke(s))
                bar(.08f,.51f,.91f,.51f)
                bar(.08f,.28f,.83f,.07f)
            }
        }
    }
}

@Composable
fun Rail(h: HomeState, expanded: Boolean, entries: List<Page> = h.menu,
         pins: List<Film> = h.pins, cursor: Int = h.cursor, edge: State<Dp>? = null) {
    val first = (cursor - entries.size - 2).coerceIn(0,(pins.size - 3).coerceAtLeast(0))
    val rows = entries.size
    val space = if(rows>5) 43 else 47
    // Measure the labels once at their final width. A split page uses the
    // spare space for ListPane, so it still gets a real 67 dp collapsed rail.
    val showLabels = expanded || edge != null
    val labels = if (edge == null) Modifier else Modifier
        .then(if (expanded) Modifier else Modifier.clearAndSetSemantics {})
        .graphicsLayer {
            // A label is one text run, so fading it requires no intermediate texture.
            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
            alpha = railLabelAlpha(railExpansion(edge.value))
        }
    val reveal = if (edge == null) Modifier else Modifier.drawWithContent {
        clipRect(right = edge.value.toPx()) { this@drawWithContent.drawContent() }
    }
    Box(Modifier.width(if(showLabels) CatalogPaneWidth else CatalogRailWidth).fillMaxHeight().then(reveal)
        .background(if(expanded) Color(0xff131517) else RailBg)) {
        @Composable fun line(page: Page?, index: Int, top: Int, channel: Film? = null) {
            val selected = (page == h.page) || (channel != null && h.page == Page.COLLECTION && h.collection?.id == channel.id)
            val focus = expanded && index == cursor
            val color = if(focus) Base else if(selected) White else Muted
            Box(Modifier.offset(y=top.dp).height(41.dp).fillMaxWidth(),contentAlignment=Alignment.CenterStart) {
                val fill = if(focus) White else if(selected && !expanded) Panel else Color.Transparent
                Row(Modifier.padding(horizontal=13.dp).fillMaxSize().highlight(focus).drawBehind {
                    if (fill != Color.Transparent) {
                        val width = edge?.let { it.value.toPx() - 26.dp.toPx() } ?: size.width
                        drawRoundRect(fill, size = Size(width, size.height), cornerRadius = CornerRadius(11.dp.toPx()))
                    }
                },
                    verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.width(41.dp),contentAlignment=Alignment.Center) {
                        if(channel != null) Avatar(channel) else Glyph(page!!,color)
                    }
                    if(showLabels) Label(channel?.title ?: page!!.title,16,color,focus,modifier=labels.padding(start=11.dp,end=6.dp))
                }
            }
        }
        entries.forEachIndexed { index, page -> line(page,index,24+space*index) }
        val cap = 24+space*rows
        if(pins.isNotEmpty()) {
            Box(Modifier.padding(start=19.dp,top=(cap+14).dp).size(28.dp,1.dp).background(Panel))
            if(showLabels) Label("Закреплённые",13,Muted,modifier=labels.padding(start=65.dp,top=(cap+5).dp))
            pins.drop(first).take(3).forEachIndexed { i,film -> line(null,rows+first+i,cap+33+i*44,film) }
        }
        line(Page.SETTINGS,entries.size+pins.size,476)
    }
}

@Composable
fun ListPane(h: HomeState) {
    val lib = h.lib
    val selected = h.area == Area.LIST && (h.inChannel || !(h.failure && h.grid().isEmpty()))
    val owners = h.subscriptions
    Column(Modifier.width(CatalogListWidth).fillMaxHeight().clipToBounds()
        .padding(top = if (h.inChannel) ChannelTop.dp else 0.dp)
        .background(if (h.inChannel) Base else Color(0xff151719))
        .padding(horizontal=11.dp,vertical=if (h.inChannel) 0.dp else 29.dp),
        verticalArrangement=Arrangement.spacedBy(7.dp)) {
        if (!h.inChannel) Label(when(h.page) {
            Page.COLLECTION -> if(h.collection?.kind==Kind.PLAYLIST) "Плейлист" else "Канал"
            else -> h.page.title
        },19,White,true,modifier=Modifier.padding(start=9.dp,bottom=15.dp))
        @Composable fun item(title: String, on: Boolean, owner: Film? = null, end: String = "") {
            val lit = on && selected
            Row(Modifier.fillMaxWidth().height(45.dp).clipToBounds().highlight(lit)
                .background(if(lit) White else if(on) Panel else Color.Transparent,Corner)
                .padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                if(owner != null) {
                    Avatar(owner,24)
                    Spacer(Modifier.width(9.dp))
                }
                Label(title,15,if(lit) Base else White,modifier=Modifier.weight(1f))
                if(end.isNotEmpty()) Label(end,13,if(lit) Panel else Muted,modifier=Modifier.padding(start=5.dp))
            }
        }
        when(h.page) {
            Page.LIBRARY -> h.shelvesShown.entries.forEachIndexed { i, entry ->
                item(entry.value,h.shelf==i,end=if(h.connected) "" else lib.list(entry.key).size.toString())
            }
            Page.SUBS -> {
                if(!h.connected) item("Войти в YouTube",h.loginRow)
                if(owners.isNotEmpty() || h.connected) item(if(h.partialChannels) "Из новых видео" else "Все каналы",h.channel=="",end=if(h.connected && owners.isEmpty()) "" else owners.size.toString())
                if(h.connected && owners.isEmpty() && h.channelsLoading) Label("Загрузка каналов…",14,Muted,modifier=Modifier.padding(10.dp))
                // The blank grid owns the error and retry control. Only show a
                // separate directory error if there are videos on the right.
                if(h.connected && h.channelsFailed && !h.channelsLoading && owners.isEmpty() && h.grid().isNotEmpty())
                    Label("Каналы не загрузились. ОК — повторить.",14,Muted,lines=3,modifier=Modifier.padding(10.dp))
                if(h.hasMore) item("Ещё видео",h.channel==MORE_ROW,end="${h.loadedOwners}/${owners.size}")
                val count = if(h.connected) 7 else if(h.hasMore) 4 else 5
                val at = if(h.channel=="+") owners.size else h.listIndex
                val first = (at-count+1).coerceIn(0,(owners.size-count).coerceAtLeast(0))
                owners.subList(first,minOf(first+count,owners.size)).forEach { owner ->
                    key(owner.id) { item(owner.title,owner.id==h.channel,owner,if(lib.isPinned(owner.id)) "✓" else "") }
                }
                if(!h.connected) item("+  Найти канал",h.channel=="+")
            }
            Page.COLLECTION -> h.collection?.let {
                if(it.kind == Kind.CHANNEL) {
                    val screen = h.channelScreen
                    if(screen.choosing >= 0) screen.sections.forEachIndexed { index, section ->
                        item(section.label,screen.choosing == index,end=if(screen.section == section) "✓" else "")
                    } else h.channelActions.forEachIndexed { index, action ->
                        val title = when(action) {
                            ChannelAction.FOLLOW -> {
                                val following = if(h.connected) screen.membership == true else lib.has("subscriptions",it)
                                if(following) "Отписаться" else "Подписаться"
                            }
                            ChannelAction.SECTION -> screen.section.label
                            ChannelAction.SEARCH -> "Поиск по каналу"
                            ChannelAction.ORDER -> if(h.oldest) "От старых ↓" else "От новых ↓"
                        }
                        item(title,h.collectionAction == index,
                            end=if(action == ChannelAction.SECTION && screen.sections.size > 1) "›" else "")
                    }
                } else item("Видео",true)
            }
            else -> Unit
        }
    }
}
