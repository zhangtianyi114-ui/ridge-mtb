package cn.ridge.mtb

import java.util.Locale
import java.text.SimpleDateFormat
import java.util.Date

data class Trail(
    val id: Int, val name: String, val city: String, val level: Int,
    val km: Double, val up: Int, val minutes: Int, val rating: Double, val votes: Int,
    val photo: Int, val terrain: Int, val kind: String, val direction: String,
    val surface: String, val note: String, val section: String, val guide: String,
    val path: String, val low: Int, val high: Int, val profile: List<Int>,
    val hints: List<String>
) {
    val grade get() = levels[level]
    val distance get() = decimal(km)
    val duration get() = (if(minutes>=60) (minutes/60).toString()+" h " else "") +
            if(minutes%60>0) (minutes%60).toString()+" min" else ""
}

val levels = listOf("初级", "中级", "高级")
val trails = listOf(
    Trail(0,"青岚山环线","杭州",1,18.6,642,90,4.8,126,
        R.drawable.hero,R.drawable.day,"林道骑行","顺时针",
        "路面干爽","北坡树根湿滑，过弯注意减速。","北坡林道",
        "两段连续爬坡，中段经过松林和观景台。后半程的弯道有碎石和裸露树根，跳台旁有绕行道。适合有林道经验的骑友。",
        "M97 333C98 320 93 315 87 314L69 311C64 309 65 303 62 299S55 294 54 290Q53 285 61 277L73 271Q84 268 80 263L67 257Q60 254 66 249L88 242C95 241 93 236 92 233L85 225C81 222 85 216 90 214L104 206C112 201 108 193 118 191L133 188C144 185 134 174 143 169L163 159Q173 157 176 151L182 132Q184 127 195 130L212 136C221 139 225 135 227 128L230 119Q231 116 235 117L252 123C259 126 259 132 262 140L270 150Q273 153 278 150L293 141Q298 138 301 145L299 174Q301 179 311 181L320 185C334 193 330 197 323 204L311 215Q307 219 312 223L342 232C351 236 343 241 334 243L314 246Q307 249 313 253L330 261C339 268 334 270 320 274L296 284C288 290 282 284 275 287L260 296C247 297 241 304 241 311Q240 322 224 320L211 320C200 321 205 335 196 338Q185 340 172 335L162 335C151 332 151 342 145 346L132 351Q122 351 116 343L97 333Z",396,680,
        listOf(0,3,2,6,5,17,22,31,32,45,43,45,54,65,62,77,72,85,78,91,88,98,95,100,71,65,54,57,52,40,37,43,51,49,57,54,63,60,66,63,72,82,78,91,94,91,74,78,69,65,49,43,46,35,40,34,37,28,23,28,18,17,22,12,14,6,5,2,3,0),listOf("松林弯","青岚峰","北坡林道","望山亭","南坡出口")),
    Trail(1,"云隙岭穿越","安吉",2,24.3,965,146,4.9,83,
        R.drawable.group,R.drawable.hills,"耐力越野","单向",
        "碎石较多","山脊迎风面有松石，石阶前可以下车推行。","山脊石阶",
        "长上坡后穿过开阔山脊，再进入连续落差和石阶。适合熟悉陡坡控速的进阶骑手。起终点不同，需安排接驳。",
        "M42 330 Q63 316 82 316L105 290 88 275 58 266Q40 253 73 248L145 222Q172 214 150 203L100 185 108 162 142 135 165 142 181 178 216 176 222 152 247 117 268 131 255 150 281 169 308 164 320 143 339 132 354 121",
        350,1040, listOf(10,12,8,25,30,28,33,35,49,54,46,61,53,71,66,81,83,78,99,85,86,58,60,43,48,31,37,35,42,17,20,0),
        listOf("东侧缓坡","云隙岭","山脊石阶","岩壁弯","竹海出口")),
    Trail(2,"竹溪绿道","杭州",0,8.4,126,42,4.7,58,
        R.drawable.forest,R.drawable.ridge,"轻越野","逆时针",
        "路面干爽","林荫下有落叶，沿溪木桥建议推行。","沿溪便道",
        "坡度平缓，多为硬土路和林间碎石路。全程只有一处短坡，适合入门练习，注意礼让步行游客。",
        "M105 330 C140 346 203 309 227 317Q265 320 266 285L275 246 315 228 330 196 300 156 305 135 Q286 95 242 126L210 159 170 147Q147 140 133 175L125 201 89 215Q43 226 55 261L79 282 76 305Z",
        64,142, listOf(0,12,10,23,34,40,28,18,12,24,34,41,58,57,64,76,79,94,100,84,86,62,56,42,25,18,23,12,14,1,0),
        listOf("溪畔桥","林间小径","沿溪便道","竹林缓坡","入口广场")),
    Trail(3,"赤岩速降线","临安",2,5.7,48,24,4.8,92,
        R.drawable.dust,R.drawable.day,"速降","单向",
        "局部湿滑","下段的两个急弯积水，训练前先检查路况。","赤岩弯",
        "山顶发车，经连续回头弯和岩石落差抵达山脚。示例为单向速降，需佩戴全盔、护具，并在有管理的专用场地练习。",
        "M92 127Q128 110 163 151T217 141L270 126 291 165 268 179 218 174 189 190 173 188Q125 198 146 216L176 215 197 229 277 218 308 234Q324 246 297 251L261 252 243 264Q226 279 188 274L165 285Q159 300 201 297L258 310 282 307Q305 311 285 334L308 354",
        162,603,listOf(100,91,92,81,77,64,65,61,63,59,56,58,48,35,33,32,25,21,18,17,22,19,15,12,8,4,0),
        listOf("发车台","石墙","赤岩弯","林间弯道","终点区"))
)

data class Post(
    val id:String, val author:String, val avatar:Int, val time:String, val kind:String,
    val title:String, val body:String, val trail:Int?, val photos:List<Int>,
    val duration:Int = 0, val likes:Int=0, val replies:Int=0, val shares:Int=0,
    val localPhoto:String="", val mine:Boolean=false, val distance:Double?=null, val climb:Int?=null,
    val media:List<String> = emptyList(),val category:Category=Category.DAILY,
    val visibility:Visibility=Visibility.PUBLIC,val details:List<String> = emptyList(),
    val runs:Int=0,val bestMs:Long?=null,val trackId:Long?=null,val condition:String="",
    val marker:Float?=null,val created:Long=0L,val simulated:Boolean=false, val downhill:Boolean=false, val descent:Int?=null
)
val samples = listOf(
    Post("kai","阿凯 Kai",R.drawable.kai,"2 小时前","林道骑行",
        "松林这段终于干了！","北坡的树根还有点滑，进弯前记得收速。",0,
        listOf(R.drawable.hero,R.drawable.flow,R.drawable.woods,R.drawable.sun,R.drawable.dust),
        5192,127,24,8),
    Post("bei","小北和她的车",R.drawable.zhi,"3 小时前","周末约骑",
        "周末去山脊看云海","两段长爬坡，山顶等齐再出发。记得检查刹车和胎压，带够水。",1,
        listOf(R.drawable.group,R.drawable.cliff,R.drawable.bike),8843,86,14,6),
    Post("forest","林间车队",R.drawable.sun,"昨天","入门体验",
        "第一次骑林道，慢一点也很开心","穿过竹林就是小溪，轻松绕了一圈。今天练习的是站姿和刹车。",2,
        listOf(R.drawable.forest,R.drawable.sun,R.drawable.woods),2542,67,9,4),
    Post("rock","阿泽",R.drawable.cliff,"昨天","速降日记",
        "压弯练习日","先走线再提速，第二个弯终于找到了节奏。",3,listOf(R.drawable.dust,R.drawable.flow),
        1346,113,17,12)
)

data class Club(val name:String,val city:String,val intro:String,val size:Int,val trail:Int,val photo:Int,val event:String)
val clubs = listOf(
    Club("松林骑行社","杭州","林道技术练习，分组骑行，出发前一起检查车况。",138,0,R.drawable.woods,"周六 08:30 · 松林入口"),
    Club("竹溪新手团","杭州","从基本站姿开始，每个路口都等最后一位队友。",56,2,R.drawable.forest,"周日 09:00 · 竹溪广场"),
    Club("山脊漫游队","安吉","探索长距离路线，沿途记录山野里的光影。",92,1,R.drawable.group,"周日 07:30 · 云隙岭山脚")
)
fun decimal(value: Double, places:Int=1) = String.format(Locale.US,"%."+places+"f",value)
fun hms(seconds:Int) = String.format(Locale.US,"%02d:%02d:%02d", seconds/3600,seconds/60%60,seconds%60)
fun stamp(epoch: Long) = SimpleDateFormat("MM月dd日 HH:mm",Locale.CHINA).format(Date(epoch))
fun ago(epoch:Long):String {
    val min=(System.currentTimeMillis()-epoch)/60000
    return when { min < 1 -> "刚刚"; min < 60 -> "$min 分钟前"; min <1440 -> "${min/60} 小时前"; else -> stamp(epoch) }
}
