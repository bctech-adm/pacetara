package tech.bimacreative.pacetara.wear

import android.content.Context
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.tasks.await
import java.io.File

/**
 * Mengirim lari selesai ke HP lewat Wearable Data Layer. Jam tidak pernah memanggil API PaceTara: tanpa token
 * login di jam. Lari disimpan di penyimpanan privat aplikasi (`files/pending/`) sampai HP menghapus DataItem-nya
 * (tanda terima, lihat WearRunReceiverService di aplikasi HP). DataItem disinkronkan otomatis saat HP tersambung.
 */
object RunSync {
    const val PATH_PREFIX = "/pacetara/run/"
    private const val ASSET_KEY = "run"

    fun pendingDir(ctx: Context) = File(ctx.filesDir, "pending").apply { mkdirs() }

    /** Menyimpan lari ke antrean jam (tulis atomik). */
    fun save(ctx: Context, clientRunId: String, json: String): File {
        val dir = pendingDir(ctx)
        val tmp = File(dir, "$clientRunId.tmp")
        tmp.writeText(json)
        val f = File(dir, "$clientRunId.json")
        tmp.renameTo(f)
        return f
    }

    suspend fun push(ctx: Context, f: File) {
        val req = PutDataMapRequest.create(PATH_PREFIX + f.nameWithoutExtension).apply {
            dataMap.putAsset(ASSET_KEY, Asset.createFromBytes(f.readBytes()))
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(ctx).putDataItem(req).await()
    }

    /** Mengirim ulang semua yang belum diterima HP (dipanggil saat aplikasi dibuka). Duplikat aman: server
     *  menolak lari ganda lewat clientRunId. */
    suspend fun pushAll(ctx: Context) {
        pendingDir(ctx).listFiles { f -> f.name.endsWith(".json") }?.forEach { runCatching { push(ctx, it) } }
    }
}

/** HP menghapus DataItem setelah lari tersimpan di HP: salinan di jam ikut dihapus. */
class SyncListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        for (event in events) {
            if (event.type != DataEvent.TYPE_DELETED) continue
            val path = event.dataItem.uri.path ?: continue
            if (!path.startsWith(RunSync.PATH_PREFIX)) continue
            val id = path.removePrefix(RunSync.PATH_PREFIX)
            if (!UUID_RE.matches(id)) continue
            File(RunSync.pendingDir(this), "$id.json").delete()
        }
    }

    private companion object {
        val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    }
}
