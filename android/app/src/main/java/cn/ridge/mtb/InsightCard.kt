package cn.ridge.mtb

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Explicitly restricted to aggregate text. No map, activity title, photo, EXIF or account information.
internal data class InsightCard(val title:String,val headline:String,val metrics:List<Pair<String,String>>,val note:String)

internal suspend fun Context.shareInsight(card:InsightCard){
    val uri=withContext(Dispatchers.IO){
        val folder=File(cacheDir,"insights").apply{mkdirs()}
        folder.listFiles()?.filter{it.lastModified()<System.currentTimeMillis()-86400000L}?.forEach{it.delete()}
        val file=File(folder,"${UUID.randomUUID()}.png")
        val bitmap=Bitmap.createBitmap(1080,1280,Bitmap.Config.ARGB_8888)
        try{
            val canvas=Canvas(bitmap)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            val lime=0xffc0fc43.toInt()
            val white=0xfff5f8f6.toInt()
            val pale=0xffbac6c1.toInt()
            fun line(text:String,y:Int,size:Int,color:Int,bold:Boolean=false,right:Boolean=false){
                paint.color=color
                paint.typeface=if(bold)Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                paint.textSize=size.toFloat()
                while(paint.measureText(text)>912 && paint.textSize>22)paint.textSize-=2
                paint.textAlign=if(right)Paint.Align.RIGHT else Paint.Align.LEFT
                canvas.drawText(text,if(right)996f else 84f,y.toFloat(),paint)
            }
            canvas.drawColor(0xff101514.toInt())
            line("RIDGE",122,60,lime,true)
            line("RIDE REPORT",119,28,pale,right=true)
            line(card.title,244,46,white,true)
            line(card.headline,408,108,lime,true)
            card.metrics.take(4).forEachIndexed{i,(label,value)->
                val y=555+i*120
                paint.color=0xff33413b.toInt()
                canvas.drawRect(84f,y-77f,996f,y-75f,paint)
                line(label,y,39,pale)
                line(value,y,48,white,true,true)
            }
            paint.color=lime
            canvas.drawRect(84f,1040f,170f,1050f,paint)
            line(card.note,1137,36,white)
            line("RIDGE   /   骑行成绩",1211,27,pale)
            file.outputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        }finally{bitmap.recycle()}
        FileProvider.getUriForFile(this@shareInsight,"$packageName.insights",file)
    }
    val send=Intent(Intent.ACTION_SEND).apply{
        type="image/png"
        putExtra(Intent.EXTRA_STREAM,uri)
        clipData=ClipData.newUri(contentResolver,"RIDGE",uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(send,"分享成绩卡片"))
}
