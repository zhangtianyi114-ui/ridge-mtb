package cn.ridge.mtb

enum class Category(val title:String,val summary:String,val hint:String,val fields:List<String> = emptyList()){
    RIDE("骑行记录","添加骑行数据、分趟成绩和照片","今天哪段路骑得最过瘾？"),
    DAILY("骑行日常","用照片和文字记录骑行","今天骑了哪条路？"),
    CONDITION("林道路况","标记碎石、积水或封闭路段","什么时候经过的？哪一段需要留意？"),
    MEET("约骑计划","集合时间、地点、难度和人数","写下行程和要带的装备",listOf("集合时间","集合地点","路线难度","人数上限")),
    GEAR("装备分享","整车、配件与调校","用起来怎么样？做过哪些调整？",listOf("车型或装备","部件和设置")),
    TIPS("技术交流","走线、过弯与控车","这次练了什么？哪里还不顺手？",listOf("技术主题","练习场地")),
    EVENT("赛事活动","时间、地点与成绩","写下活动安排或赛后感受",listOf("活动时间","活动地点","项目或成绩"));

    companion object {
        fun parse(key:String?)=entries.firstOrNull{it.name==key}?:DAILY
    }
}

enum class Visibility(val title:String) {
    PUBLIC("旧版草稿"),TEAM("车队标记"),PRIVATE("我的动态");
    companion object {
        fun parse(s:String?)=entries.firstOrNull{it.name==s}?:PUBLIC
    }
}

internal const val MAX_PHOTOS=9
internal val sampleMedia=mapOf("@flow" to R.drawable.flow,"@hero" to R.drawable.hero,"@sun" to R.drawable.sun,
    "@woods" to R.drawable.woods,"@forest" to R.drawable.forest)
internal val surfaces=listOf("路面干爽","局部湿滑","碎石较多","倒树挡路","局部积水","道路封闭")
internal fun String.localImage():String?=takeIf{it.isNotBlank() && it !in sampleMedia}

internal data class Publication(
    val category:Category,val title:String,val body:String,val route:Int?,val media:List<String>,
    val ride:Ride?,val visibility:Visibility,val hidden:Boolean,
    val details:List<String>,val condition:String,val position:Float
) {
    val valid get()=title.isNotBlank() && title.length<=40 && body.length<=1200 &&
        media.size<=MAX_PHOTOS && (route==null || trailById(route)!=null) &&
        when(category) {
            Category.RIDE -> ride!=null
            Category.CONDITION -> route!=null && condition in surfaces && position in 0f..1f
            Category.MEET -> details.size>=2 && details[0].isNotBlank() && details[1].isNotBlank()
            else -> true
        }
    val linkedRide get()=ride.takeIf{category==Category.RIDE}
    val trackId get()=linkedRide?.takeIf{!hidden && (it.isDemo || it.fixes>=2)}?.id
    val labels get()=category.fields.zip(details).mapNotNull { (label,text)->
        text.trim().takeIf{it.isNotEmpty()}?.let{"$label  ·  $it"}
    }
}

internal fun Post.fileAt(i:Int)=media.getOrNull(i)?.localImage()
internal fun List<String>.coverFirst(index:Int):List<String> =
    if(index !in indices || index==0)this else listOf(get(index))+filterIndexed{i,_->i!=index}

internal fun Store.follows(p:Post)=!p.mine && flag("author-${p.author}",flag("follow-${p.id}"))
internal fun Store.follow(p:Post,value:Boolean=!follows(p))=set("author-${p.author}",value)
