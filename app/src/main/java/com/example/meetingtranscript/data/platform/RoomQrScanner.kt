package com.example.meetingtranscript.data.platform

import android.app.Activity
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/** Google Play services owns the camera UI; no image or scan result is logged. */
class RoomQrScanner(private val activity: Activity) {
    fun scan(result: (String?, String?) -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom().build()
        runCatching {
            GmsBarcodeScanning.getClient(activity, options).startScan()
                .addOnSuccessListener { result(it.rawValue, null) }
                .addOnCanceledListener { result(null, null) }
                .addOnFailureListener { result(null, "無法開啟掃描，請確認 Google Play 服務與網路，或手動輸入代碼。") }
        }.onFailure { result(null, "目前無法使用掃描功能，請手動輸入代碼。") }
    }
}
