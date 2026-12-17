package replay.app

import java.util.Locale

object AudioFormatLabel {
    fun of(name:String,mime:String):String {
        val ext=name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val type=mime.substringBefore(';').trim().lowercase(Locale.ROOT)
        return when(ext){
            "flac","mp3","ogg","oga","opus","aac","m4a","mp4","wav","wave","aiff","aif","alac","wma","ape","mka","amr","ac3","eac3","dsf","dff","wv" -> ext.uppercase(Locale.ROOT)
            else -> when(type){
                "audio/flac","audio/x-flac" -> "FLAC"
                "audio/mpeg","audio/mp3" -> "MP3"
                "audio/ogg","application/ogg","audio/vorbis" -> "OGG"
                "audio/opus" -> "OPUS"
                "audio/mp4","audio/x-m4a" -> "M4A"
                "audio/aac" -> "AAC"
                "audio/wav","audio/x-wav","audio/wave" -> "WAV"
                else -> "AUDIO"
            }
        }
    }
}
