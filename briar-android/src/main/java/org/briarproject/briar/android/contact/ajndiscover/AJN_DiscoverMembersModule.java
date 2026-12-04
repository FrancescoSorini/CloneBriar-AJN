package org.briarproject.briar.android.contact.ajndiscover;

import org.briarproject.briar.android.viewmodel.ViewModelKey;

import androidx.lifecycle.ViewModel;
import dagger.Binds;
import dagger.Module;
import dagger.multibindings.IntoMap;

@Module
public abstract class AJN_DiscoverMembersModule {

	@Binds
	@IntoMap
	@ViewModelKey(AJN_DiscoverMembersViewModel.class)
	abstract ViewModel bindDiscoverMembersViewModel(
			AJN_DiscoverMembersViewModel AJNDiscoverMembersViewModel);
}
