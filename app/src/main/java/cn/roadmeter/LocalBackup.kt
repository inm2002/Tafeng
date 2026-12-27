package cn.roadmeter

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Only a blank library is eligible. Both course libraries share the publisher lock.
 * The old settings and staged directory names form an undo record before anything moves;
 * a receipt in the same transaction as the rides distinguishes process death from success.
 */
internal class LocalBackup(private val app:Context,private val store:Store) {
    private val prefs=app.getSharedPreferences("settings",Context.MODE_PRIVATE)
    private val courses=CourseLibrary(app.filesDir)
    private val root=File(app.noBackupFilesDir,stageName)
    private val pending=File(root,"pending")
    private val routes=BackupLibrary(app.filesDir)
    private val segments=BackupLibrary(File(app.filesDir,"personal-segments"))
    private val stagedRoutes=BackupLibrary(File(root,"routes"))
    private val stagedSegments=BackupLibrary(File(root,"segments"))

    fun archive(file:File):BackupSummary=courses.withStableEntries {
        store.writableDatabase.transaction(exclusive=false) {
            BackupDatabase.requireIdle(this)
            val allRoutes=routes.entries()
            val allSegments=segments.entries()
            val info=BackupSummary(System.currentTimeMillis(),BackupDatabase.count(this),allRoutes.size,allSegments.size)
            BackupArchive.write(file,info) { out ->
                BackupSettings.write(out,prefs.all)
                BackupDatabase.write(this,out)
                routes.write(out,allRoutes)
                segments.write(out,allSegments)
            }
            info
        }
    }

    fun requireEmpty() {
        BackupDatabase.requireEmpty(store.readableDatabase)
        routes.requireEmpty()
        segments.requireEmpty()
    }

    private fun move(source:File,target:File) {
        val parent=target.parentFile ?: throw IOException()
        if(!parent.isDirectory && !parent.mkdirs())throw IOException()
        // Android's same-volume rename can replace an empty directory but never a nonempty one.
        if(!source.renameTo(target))throw IOException("暂时无法写入路线库。")
    }

    private fun prepareUndo(token:String) {
        val next=File(root,"preparing")
        next.outputStream().use { file ->
            val out=DataOutputStream(file.buffered())
            out.writeUTF(token)
            BackupSettings.write(out,prefs.all)
            out.writeLong(prefs.getLong(BackupSettings.batteryCutoff,0))
            out.flush()
            file.fd.sync()
        }
        move(next,pending)
    }

    private fun hasReceipt(db:SQLiteDatabase,token:String):Boolean {
        val exists=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='restore_receipt'",null)
            .use { it.moveToFirst() }
        return exists && db.rawQuery("SELECT 1 FROM restore_receipt WHERE token=?",arrayOf(token)).use { it.moveToFirst() }
    }

    private fun finish() {
        if(pending.exists()) {
            DataInputStream(pending.inputStream().buffered()).use { old ->
                val token=old.readUTF()
                if(!hasReceipt(store.readableDatabase,token)) {
                    val before=BackupSettings.read(old)
                    val cutoff=old.readLong().takeIf { it!=0L }
                    if(!stagedRoutes.dir.exists() && routes.dir.exists())move(routes.dir,stagedRoutes.dir)
                    if(!stagedSegments.dir.exists() && segments.dir.exists())move(segments.dir,stagedSegments.dir)
                    BackupSettings.apply(prefs,before,cutoff)
                }
            }
            if(!pending.delete())throw IOException("备份恢复尚未完成。")
        }
        // Once pending is gone no further rollback is possible or needed. Leftover private
        // staging files should never block recording on low-storage devices.
        if(root.exists())root.deleteRecursively()
    }

    fun restore(file:File,expected:BackupSummary) = courses.withStableEntries {
        finish()
        if(root.exists())throw BackupUnavailable("暂存文件未清理，请检查手机空间。")
        requireEmpty()
        try {
            BackupArchive.open(file) { input,info ->
                checkBackup(info==expected)
                val settings=BackupSettings.read(input)
                store.writableDatabase.transaction(exclusive=false) {
                    requireEmpty()
                    BackupDatabase.read(this,input,info)
                    stagedRoutes.stage(input,info.routes,segment=false)
                    stagedSegments.stage(input,info.segments,segment=true)
                    checkBackup(input.read()==-1)
                    val token=UUID.randomUUID().toString()
                    execSQL("CREATE TABLE IF NOT EXISTS restore_receipt(slot INTEGER PRIMARY KEY,token TEXT NOT NULL)")
                    execSQL("INSERT OR REPLACE INTO restore_receipt(slot,token) VALUES(1,?)",arrayOf(token))
                    routes.requireEmpty()
                    segments.requireEmpty()
                    prepareUndo(token)
                    move(stagedRoutes.dir,routes.dir)
                    move(stagedSegments.dir,segments.dir)
                    BackupSettings.apply(prefs,settings,System.currentTimeMillis())
                }
            }
        } finally {
            finish()
        }
    }

    companion object {
        private const val stageName="tf-restore-v1"
        fun hasStage(app:Context)=File(app.noBackupFilesDir,stageName).exists()
        fun hasPending(app:Context)=File(File(app.noBackupFilesDir,stageName),"pending").exists()

        /** Invoked off the main thread before any UI or service opens the ride database. */
        fun reconcile(app:Context) {
            Store(app).use { store ->
                LocalBackup(app,store).run { courses.withStableEntries { finish() } }
            }
        }
    }
}
