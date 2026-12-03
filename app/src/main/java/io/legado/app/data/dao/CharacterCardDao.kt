package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.CharacterCard

@Dao
interface CharacterCardDao {

    @Query("select * from characterCards where bookUrl = :bookUrl and name = :name")
    fun get(bookUrl: String, name: String): CharacterCard?

    @Query("select * from characterCards where bookUrl = :bookUrl order by updatedAt desc")
    fun getByBook(bookUrl: String): List<CharacterCard>

    @Query("select * from characterCards where bookUrl = :bookUrl and (name = :name or name like '%' || :name || '%' or aliases like '%' || :name || '%' or courtesyName like '%' || :name || '%')")
    fun getByNameOrAlias(bookUrl: String, name: String): CharacterCard?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(card: CharacterCard)

    @Query("delete from characterCards where bookUrl = :bookUrl")
    fun delByBook(bookUrl: String)

    @Query("delete from characterCards where bookUrl = :bookUrl and name = :name")
    fun deleteByName(bookUrl: String, name: String)
}
