package org.briarproject.briar.android.contact.ajndiscover;

import org.briarproject.bramble.plugin.ajndiscovery.AJN_UserDiscoveryEngine;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_BrambleBLEDiscoveryEngine;
import org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectDiscoveryEngine;
import org.briarproject.briar.android.viewmodel.ViewModelKey;

import javax.inject.Named;

import androidx.lifecycle.ViewModel;
import dagger.Binds;
import dagger.Module;
import dagger.multibindings.IntoMap;

@Module
public abstract class AJN_DiscoverMembersModule {

	@Binds
	@Named("ajn_ble_discovery")
	abstract AJN_UserDiscoveryEngine bindBluetoothDiscoveryEngine(
			AJN_BrambleBLEDiscoveryEngine engine);

	@Binds
	@Named("ajn_wifi_direct_discovery")
	abstract AJN_UserDiscoveryEngine bindWifiDirectDiscoveryEngine(
			AJN_WifiDirectDiscoveryEngine engine);

	@Binds
	@IntoMap
	@ViewModelKey(AJN_DiscoverMembersViewModel.class)
	abstract ViewModel bindDiscoverMembersViewModel(
			AJN_DiscoverMembersViewModel AJNDiscoverMembersViewModel);
}
