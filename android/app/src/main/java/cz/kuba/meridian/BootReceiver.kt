package cz.kuba.meridian

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 4.8.0: Start s rádiem (Nastavení → Chování aplikace → Spouštět s rádiem).
 * Po zapnutí rádia spustí službu Jízda (Kniha jízd počítá hned, i než se Meridian otevře)
 * a zkusí otevřít Meridian. Android 10 otevření okna z pozadí může zakázat – pak se Meridian
 * otevře až klepnutím, nebo sám, pokud je nastavený jako domovská obrazovka rádia.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Bar.enable(context) // zkouška: rádio po startu služby přístupnosti maže – zapnout lištu znovu
        if (!context.getSharedPreferences("meridian_set", Context.MODE_PRIVATE).getBoolean("start", true)) return
        Drive.init(context)
        DriveService.start(context)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) return // po aktualizaci jen služba
        try {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { }
    }
}
