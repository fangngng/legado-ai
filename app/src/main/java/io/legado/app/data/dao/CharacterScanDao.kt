package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.CharacterScan

@Dao
interface CharacterScanDao {

    @Query("select * from characterScans where bookUrl = :bookUrl")
    fun get(bookUrl: String): CharacterScan?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(scan: CharacterScan)

    @Query("delete from characterScans where bookUrl = :bookUrl")
    fun delByBook(bookUrl: String)
}
