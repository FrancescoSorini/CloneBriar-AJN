package org.briarproject.briar.identity;

import org.briarproject.briar.api.identity.AuthorManager;
import org.briarproject.briar.api.identity.AJN_UserIdentityManager;
import org.briarproject.bramble.api.lifecycle.LifecycleManager;

import javax.inject.Inject;
import javax.inject.Singleton;

import dagger.Module;
import dagger.Provides;

@Module
public class IdentityModule {

	public static class EagerSingletons {
		@Inject
		AuthorManager authorManager;

		@Inject
		AJN_UserIdentityManager userIdentityManager;
	}

	@Provides
	@Singleton
	AuthorManager provideAuthorManager(AuthorManagerImpl authorManager) {
		return authorManager;
	}

	@Provides
	@Singleton
	AJN_UserIdentityManager provideUserIdentityManager(
			LifecycleManager lifecycleManager,
			AJN_UserIdentityManagerImpl userIdentityManager) {
		lifecycleManager.registerOpenDatabaseHook(userIdentityManager);
		return userIdentityManager;
	}
}
