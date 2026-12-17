package replay.app

object ReadPolicy {
    const val READ_AHEAD = 64 * 1024
    private const val NEAR = 256 * 1024L
    fun downloadOffset(position:Long,offset:Long,prefix:Long,completeMode:Boolean):Long {
        if(completeMode)return 0L
        if(position<offset)return if(position<NEAR)0L else position
        if(position-offset>prefix && position-offset-prefix>NEAR)return position
        return offset
    }
}
