package cn.roadmeter

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** Read a consistent WAL snapshot as rows. Only the installed schema can generate SQL. */
internal object BackupDatabase {
    private val tables=listOf("rides","ride_context","samples","events","laps","ride_battery","segment_results","segment_reviews")
    private const val maxRows=50_000_000

    fun count(db:SQLiteDatabase):Int =
        db.compileStatement("SELECT COUNT(*) FROM rides").use { it.simpleQueryForLong().toInt() }

    fun requireIdle(db:SQLiteDatabase) {
        if(db.rawQuery("SELECT 1 FROM rides WHERE state<>'saved' LIMIT 1",null).use { it.moveToFirst() })
            throw BackupUnavailable("请先结束或处理待恢复的骑行。")
    }

    fun requireEmpty(db:SQLiteDatabase) {
        if(tables.any { name -> db.rawQuery("SELECT 1 FROM $name LIMIT 1",null).use { it.moveToFirst() } })
            throw BackupUnavailable(occupiedLibrary)
    }

    private data class Column(val name:String,val type:String)
    private fun columns(db:SQLiteDatabase,table:String):List<Column> =
        db.rawQuery("PRAGMA table_info($table)",null).use { c ->
            buildList {
                while(c.moveToNext()) add(Column(c.getString(1),c.getString(2)))
            }.sortedBy { it.name }
        }

    private fun List<Column>.projection()=joinToString(",") { "\""+it.name+"\"" }

    fun write(db:SQLiteDatabase,out:DataOutputStream) {
        out.writeInt(rideDatabaseVersion)
        for(table in tables) {
            val cols=columns(db,table)
            val fields=cols.projection()
            out.writeUTF("$table:$fields")
            // Rowid order keeps equal-timestamp sensor readings and events in insertion order.
            db.rawQuery("SELECT $fields FROM $table ORDER BY rowid",null).use { c ->
                var rows=0
                while(c.moveToNext()) {
                    checkBackup(++rows<=maxRows)
                    out.writeByte(1)
                    for(i in cols.indices) {
                        val type=c.getType(i)
                        out.writeByte(type)
                        when(type) {
                            Cursor.FIELD_TYPE_NULL -> Unit
                            Cursor.FIELD_TYPE_INTEGER -> out.writeLong(c.getLong(i))
                            Cursor.FIELD_TYPE_FLOAT -> out.writeDouble(c.getDouble(i).also {checkBackup(it.isFinite())})
                            Cursor.FIELD_TYPE_STRING -> out.writeUTF(c.getString(i))
                            else -> throw IOException("骑行数据格式不支持。")
                        }
                    }
                }
                out.writeByte(0)
            }
        }
    }

    /** Caller owns one transaction covering every table, constraints, and the publication receipt. */
    fun read(db:SQLiteDatabase,input:DataInputStream,summary:BackupSummary) {
        if(input.readInt()!=rideDatabaseVersion)throw BackupUnavailable("此备份的数据版本与当前踏风不兼容。")
        for(table in tables) {
            val cols=columns(db,table)
            val fields=cols.projection()
            checkBackup(input.readUTF()=="$table:$fields")
            val parameters=List(cols.size){"?"}.joinToString(",")
            db.compileStatement("INSERT INTO $table($fields) VALUES($parameters)").use { insert ->
                var rows=0
                while(true) {
                    val marker=input.readUnsignedByte()
                    if(marker==0)break
                    checkBackup(marker==1 && ++rows<=maxRows)
                    for(i in cols.indices) {
                        val col=cols[i]
                        when(input.readUnsignedByte()) {
                            Cursor.FIELD_TYPE_NULL -> {
                                checkBackup(col.name!="id" && col.name!="ride")
                                insert.bindNull(i+1)
                            }
                            Cursor.FIELD_TYPE_INTEGER -> {
                                checkBackup(col.type=="INTEGER" || col.type=="REAL")
                                insert.bindLong(i+1,input.readLong())
                            }
                            Cursor.FIELD_TYPE_FLOAT -> {
                                checkBackup(col.type=="REAL")
                                insert.bindDouble(i+1,input.readDouble().also { checkBackup(it.isFinite()) })
                            }
                            Cursor.FIELD_TYPE_STRING -> {
                                checkBackup(col.type=="TEXT")
                                insert.bindString(i+1,input.readUTF())
                            }
                            else -> throw IOException("无法读取骑行数据。")
                        }
                    }
                    insert.executeInsert()
                }
                if(table=="rides")checkBackup(rows==summary.rides)
            }
        }
        checkBackup(!db.rawQuery("""SELECT 1 FROM rides WHERE state<>'saved' OR id<=0 OR last<start OR
            elapsed<0 OR active<0 OR active>elapsed OR distance<0 OR ascent<0 OR ftpAtStart NOT BETWEEN 0 AND 2500 LIMIT 1""",null)
            .use { it.moveToFirst() })
        checkBackup(!db.rawQuery("""SELECT 1 FROM samples WHERE time IS NULL OR elapsed IS NULL OR
            distance<0 OR lat NOT BETWEEN -90 AND 90 OR lon NOT BETWEEN -180 AND 180 LIMIT 1""",null)
            .use { it.moveToFirst() })
        checkBackup(!db.rawQuery("PRAGMA foreign_key_check",null).use {it.moveToFirst()})
    }
}

internal const val occupiedLibrary = "仅可恢复到没有骑行记录、路书或赛段的设备。现有数据已保留。"
internal class BackupUnavailable(message:String):IOException(message)
