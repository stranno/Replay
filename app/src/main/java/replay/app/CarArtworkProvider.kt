package replay.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.FileNotFoundException

/** Read-only cached artwork, never audio or a filesystem path supplied by a caller.
 * Keep account/source authorization at the actual open, not only at browse time. */
class CarArtworkProvider : ContentProvider() {
    companion object {
        internal fun uri(t:Track):Uri? {
            val file=ArtCache.find(t)?:return null
            return Uri.Builder().scheme("content").authority(Library.app.packageName+".carart")
                .appendPath(t.account.toString()).appendPath(t.chat.toString()).appendPath(t.message.toString())
                .appendPath(file.nameWithoutExtension).build()
        }
        internal fun verifiedAuto(context:Context,pkg:String?,uid:Int):Boolean {
            if(pkg!=CarBrowser.AUTO)return false
            return runCatching {
                val pm=context.packageManager
                val app=pm.getApplicationInfo(CarBrowser.AUTO,0)
                fun system(flags:Int)=flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)!=0
                app.uid==uid && (system(app.flags)||(
                    system(pm.getApplicationInfo("com.google.android.gms",0).flags)&&
                        pm.checkSignatures(CarBrowser.AUTO,"com.google.android.gms")==android.content.pm.PackageManager.SIGNATURE_MATCH))
            }.getOrDefault(false)
        }
    }
    override fun onCreate()=true
    override fun getType(uri:Uri)="image/jpeg"
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        val c=context?:throw FileNotFoundException()
        val uid=Binder.getCallingUid()
        if(mode!="r" || (uid!=Process.myUid() && !verifiedAuto(c,callingPackage,uid)))throw SecurityException("Artwork access denied")
        val p=uri.pathSegments
        if(uri.authority!=c.packageName+".carart"||p.size!=4||!CarPolicy.validKey(p.take(3).joinToString("/"))||
            !p[3].matches(Regex("[a-f0-9]{64}")))throw FileNotFoundException()
        val t=Library.track(p.take(3).joinToString("/"))?:throw FileNotFoundException()
        val file=ArtCache.find(t)?.takeIf{it.nameWithoutExtension==p[3] && it.isFile}?:throw FileNotFoundException()
        return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
