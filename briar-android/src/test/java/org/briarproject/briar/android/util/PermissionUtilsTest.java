package org.briarproject.briar.android.util;

import android.app.Application;
import android.provider.Settings;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.RuntimeEnvironment;

import static org.briarproject.briar.android.util.PermissionUtils.isLocationEnabledForWiFiDirect;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 27, application = Application.class)
public class PermissionUtilsTest {

	@Test
	public void testWifiDirectLocationModeOnPrePieAndroid() {
		Application app = RuntimeEnvironment.getApplication();
		Settings.Secure.putInt(app.getContentResolver(), Settings.Secure.LOCATION_MODE,
				Settings.Secure.LOCATION_MODE_OFF);
		assertFalse(isLocationEnabledForWiFiDirect(app));

		Settings.Secure.putInt(app.getContentResolver(), Settings.Secure.LOCATION_MODE,
				Settings.Secure.LOCATION_MODE_BATTERY_SAVING);
		assertTrue(isLocationEnabledForWiFiDirect(app));
	}
}
