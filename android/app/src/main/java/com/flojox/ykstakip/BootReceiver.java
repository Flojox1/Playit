package com.flojox.ykstakip;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Cihaz yeniden açılınca süren kilidi geri başlatır. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()) && Lock.until(c) > System.currentTimeMillis()) LockService.start(c);
    }
}
