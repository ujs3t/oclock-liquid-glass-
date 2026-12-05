package com.oclock.liquidglass

/** Reversible hover transaction. Repeated LOCATION in one cell never swaps neighbors back. */
internal class HomeDragSession(layout: LauncherLayout, val id: String) {
    val baseline=layout.items.map { it.copy() }
    private var current=baseline
    private var lastTarget: Pair<Int,Int>?=null
    private var beforeFolder: List<HomeItem>?=null
    var groupedFolderId: String?=null; private set
    var groupedExisting: Boolean=false; private set
    var groupedAppKey: String?=null; private set
    val draggedItem get()=current.find { it.id==id } ?: baseline.first { it.id==id }
    fun folderCandidate(page:Int,cell:Int): HomeItem? {
        val active=current.find { it.id==id && it.kind=="app" } ?: return null
        return current.firstOrNull { it.id!=id && it.page==page && it.cell==cell &&
            (it.kind=="app" || (it.kind=="folder" && active.target !in it.target.split('\n'))) }
    }
    fun previewFolder(targetId:String,newFolderId:String): List<HomeItem>? {
        if(groupedFolderId!=null) return null
        val active=current.firstOrNull { it.id==id && it.kind=="app" } ?: return null
        val target=current.firstOrNull { it.id==targetId && it.id!=id } ?: return null
        val model=LauncherLayout(current.map { it.copy() }.toMutableList())
        val folderId=if(target.kind=="folder") target.id else newFolderId
        val isExisting=target.kind=="folder"
        val grouped=when(target.kind) {
            "app" -> model.group(target.id,active.id,folderId) // Folder occupies the target, not the source.
            "folder" -> if(active.target in target.target.split('\n')) false else model.folder(target.target.split('\n')+active.target,target.id,target.page)
            else -> false
        }
        if(!grouped) return null
        beforeFolder=current.map { it.copy() }; current=model.items.map { it.copy() }
        groupedFolderId=folderId; groupedExisting=isExisting; groupedAppKey=active.target
        return current.map { it.copy() }
    }
    fun clearFolderPreview(): List<HomeItem>? {
        val previous=beforeFolder ?: return null
        current=previous; beforeFolder=null; groupedFolderId=null; groupedExisting=false; groupedAppKey=null; lastTarget=null
        return current.map { it.copy() }
    }
    fun preview(page:Int,cell:Int): List<HomeItem>? {
        if(groupedFolderId!=null) return null
        if(lastTarget==(page to cell)) return null
        val model=LauncherLayout(current.map { it.copy() }.toMutableList())
        val active=model.items.find { it.id==id } ?: return null
        val result=if(model.move(id,page,cell)) model.items.map { it.copy() }
            else HomeEditSession.reflow(current,id,page,cell,active.spanX,active.spanY) ?: return null
        lastTarget=page to cell
        if(result==current) return null
        current=result
        return result.map { it.copy() }
    }
}
