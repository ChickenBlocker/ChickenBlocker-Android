package io.github.chickenblocker.guardian;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class PolicyReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        PolicyController controller = new PolicyController(context);
        if (controller.isDeviceOwner()) {
            controller.reconcileSelectedPolicies();
        }
    }
}
