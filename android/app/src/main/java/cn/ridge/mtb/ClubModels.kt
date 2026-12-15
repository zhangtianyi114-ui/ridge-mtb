package cn.ridge.mtb

internal fun localCommunityPosts(posts:List<Post>)=posts.filter{it.mine && it.visibility==Visibility.PUBLIC}
internal fun Post.archivedSample()=copy(time="",likes=0,replies=0,shares=0)

internal data class ClubNotice(
    val id:Long, val thread:Long, val text:String, val likes:Int, val replies:Int,
    val latestName:String?=null, val latestText:String?=null, val latestAt:Long?=null
) {
    init {
        require(id>0 && thread>0 && likes>=0 && replies>=0 && (likes>0 || replies>0))
        require(id==thread || replies==0)
        if(replies>0) require(!latestName.isNullOrBlank() && !latestText.isNullOrBlank() && latestAt!=null)
        else require(latestName==null && latestText==null && latestAt==null)
    }
    val summary get()=listOfNotNull(
        if(replies>0)"$replies 条评论" else null,
        if(likes>0)"$likes 个赞" else null
    ).joinToString("  ·  ")
}

internal fun mergeClubInbox(previous:List<ClubNotice>,page:List<ClubNotice>,before:Long):List<ClubNotice>{
    if(before==0L)return page.distinctBy{it.id}
    // Reply deletions can move a thread to an older page between requests.
    val byId=previous.associateByTo(linkedMapOf()){it.id}
    page.forEach{byId[it.id]=it}
    return byId.values.toList()
}
