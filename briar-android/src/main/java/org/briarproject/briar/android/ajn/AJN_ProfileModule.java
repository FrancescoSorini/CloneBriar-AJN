package org.briarproject.briar.android.ajn;

import org.briarproject.briar.android.viewmodel.ViewModelKey;

import androidx.lifecycle.ViewModel;
import dagger.Binds;
import dagger.Module;
import dagger.multibindings.IntoMap;

@Module
public abstract class AJN_ProfileModule {

	@Binds
	@IntoMap
	@ViewModelKey(AJN_ProfileViewModel.class)
	abstract ViewModel bindAJN_ProfileViewModel(
			AJN_ProfileViewModel ajnProfileViewModel);
}
