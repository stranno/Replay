package replay.app

fun main() {
    // Cold start and ordinary sequential reads retain the current download.
    check(ReadPolicy.downloadOffset(0,0,0,false)==0L)
    check(ReadPolicy.downloadOffset(128*1024L,0,64*1024L,false)==0L)
    check(ReadPolicy.downloadOffset(512*1024L,0,1024*1024L,false)==0L)
    // Ogg duration probe, then return to the head; full-file mode never seeks remotely.
    check(ReadPolicy.downloadOffset(11749078,0,221187,false)==11749078L)
    check(ReadPolicy.downloadOffset(221187,11749078,65307,false)==0L)
    check(ReadPolicy.downloadOffset(11749078,0,221187,true)==0L)
    // A normal seek back into a distant, earlier part of the stream.
    check(ReadPolicy.downloadOffset(2_000_000,8_000_000,1_000_000,false)==2_000_000L)
    check(ReadPolicy.downloadOffset(8_100_000,8_000_000,1_000_000,false)==8_000_000L)
    check(ReadPolicy.READ_AHEAD==65536)
    check(AudioFormatLabel.of("Same title.FLAC","application/octet-stream")=="FLAC")
    check(AudioFormatLabel.of("Same title.ogg","audio/ogg")=="OGG")
    check(AudioFormatLabel.of("Same title.mp3","audio/mpeg")=="MP3")
    check(AudioFormatLabel.of("unknown","audio/opus")=="OPUS")
    check(AudioFormatLabel.of("track.m4a","audio/mp4")=="M4A")
    check(AudioFormatLabel.of("unknown","application/octet-stream")=="AUDIO")
    println("15 format and range policy checks passed")
}
