package com.podcastmbab.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random

/** Spec 09 — le lecteur lit la capture pendant qu'elle grossit, y compris après un « seek ». */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CaptureDataSourceTest {

    private fun fakeCaptures(cap: StreamCaptures.Capture): StreamCaptures {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(ctx, com.podcastmbab.data.db.AppDatabase::class.java).build()
        return StreamCaptures(ctx, db, com.podcastmbab.data.repo.SettingsRepository(ctx)).also { sc ->
            val f = StreamCaptures::class.java.getDeclaredField("captures").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (f.get(sc) as MutableMap<Long, StreamCaptures.Capture>)[cap.episodeId] = cap
        }
    }

    @Test fun readsGrowingFileAndSeeks() {
        val data = Random(1).nextBytes(300_000)
        val file = File.createTempFile("cap", ".mp3")
        val cap = StreamCaptures.Capture(42, file)
        val captures = fakeCaptures(cap)
        // Écrivain lent : 10 Ko toutes les 5 ms
        thread {
            cap.totalLength = data.size.toLong()
            cap.headers.countDown()
            FileOutputStream(file).use { out ->
                var p = 0
                while (p < data.size) {
                    val n = minOf(10_000, data.size - p)
                    out.write(data, p, n); out.flush()
                    p += n
                    cap.written = p.toLong()
                    Thread.sleep(5)
                }
            }
            cap.done = true
        }
        val ds = CaptureDataSource(captures)
        assertEquals(300_000L, ds.open(DataSpec(Uri.parse("pmcache://42/episode.mp3"))))
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(7_000)
        while (true) {
            val r = ds.read(buf, 0, buf.size)
            if (r == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, r)
        }
        ds.close()
        assertArrayEquals(data, out.toByteArray())

        // Ouverture à une position (seek)
        val ds2 = CaptureDataSource(captures)
        assertEquals(100_000L, ds2.open(DataSpec.Builder().setUri("pmcache://42/episode.mp3").setPosition(200_000).build()))
        val r = ds2.read(buf, 0, 10)
        assertEquals(10, r)
        assertArrayEquals(data.copyOfRange(200_000, 200_010), buf.copyOf(10))
        ds2.close()
    }
}
