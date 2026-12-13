package tech.bimacreative.pacetara

import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/**
 * Menerima lari yang direkam aplikasi jam Wear OS (DataItem `/pacetara/run/<clientRunId>` berisi aset JSON).
 * Data Layer hanya meneruskan item dari aplikasi berpaket dan berkunci tanda tangan sama, terenkripsi antar
 * perangkat berpasangan. Berkas ditulis ke `files/wear_inbox/`; Dart (UploadQueue.importWear) memindahkannya
 * ke antrean upload akun yang login. Setelah tersimpan, DataItem dihapus: jam melihat penghapusan itu sebagai
 * tanda terima dan menghapus salinannya. Isi rute tidak pernah di-log.
 */
class WearRunReceiverService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        val client = Wearable.getDataClient(this)
        for (event in events) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            val item = event.dataItem
            if (item.uri.path?.startsWith(RUN_PATH_PREFIX) != true) continue
            // Gagal membaca aset (mis. koneksi putus): item dibiarkan, dicoba lagi pada perubahan berikutnya.
            val handled = runCatching { receive(item) }.getOrDefault(false)
            if (handled) runCatching { Tasks.await(client.deleteDataItems(item.uri)) }
        }
    }

    /** true = item selesai diproses (tersimpan, atau ditolak karena tidak valid) dan boleh dihapus. */
    private fun receive(item: DataItem): Boolean {
        val asset = DataMapItem.fromDataItem(item).dataMap.getAsset(ASSET_KEY) ?: return true
        val fd = Tasks.await(Wearable.getDataClient(this).getFdForAsset(asset))
        val bytes = fd.inputStream.use { readLimited(it) } ?: return true
        val id = runCatching { JSONObject(String(bytes, Charsets.UTF_8)).getString("clientRunId") }.getOrNull()
        if (id == null || !UUID_RE.matches(id)) return true
        val dir = File(filesDir, "wear_inbox").apply { mkdirs() }
        val tmp = File(dir, "$id.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(File(dir, "$id.json"))) {
            tmp.delete()
            return false
        }
        return true
    }

    /** Membaca maksimal [MAX_BYTES]; null jika lebih besar (bukan lari yang wajar). */
    private fun readLimited(input: InputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > MAX_BYTES) return null
            out.write(buf, 0, n)
        }
    }

    private companion object {
        const val RUN_PATH_PREFIX = "/pacetara/run/"
        const val ASSET_KEY = "run"
        // Lari 24 jam dengan titik tiap 2 detik ±2 MB; 8 MB cukup longgar.
        const val MAX_BYTES = 8 * 1024 * 1024
        val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    }
}
