package org.briarproject.briar.android.ajn;

import android.app.Application;

import org.briarproject.bramble.api.db.DatabaseExecutor;
import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.db.TransactionManager;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.identity.LocalAuthor;
import org.briarproject.bramble.api.lifecycle.LifecycleManager;
import org.briarproject.bramble.api.system.AndroidExecutor;
import org.briarproject.briar.api.forum.Forum;
import org.briarproject.briar.api.forum.ForumManager;
import org.briarproject.briar.api.forum.ForumPostHeader;
import org.briarproject.briar.api.identity.AJN_AppUserIdentity;
import org.briarproject.briar.api.identity.AJN_UserIdentityManager;
import org.briarproject.briar.android.viewmodel.DbViewModel;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.util.concurrent.Executor;

import javax.inject.Inject;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_ProfileViewModel extends DbViewModel {

	private final IdentityManager identityManager;
	private final AJN_UserIdentityManager userIdentityManager;
	private final ForumManager forumManager;

	private final MutableLiveData<AJN_AppUserIdentity> userIdentityLiveData =
			new MutableLiveData<>();
	private final MutableLiveData<Integer> contributorForumCount =
			new MutableLiveData<>();

	@Inject
	public AJN_ProfileViewModel(
			Application application,
			@DatabaseExecutor Executor dbExecutor,
			LifecycleManager lifecycleManager,
			TransactionManager db,
			AndroidExecutor androidExecutor,
			IdentityManager identityManager,
			AJN_UserIdentityManager userIdentityManager,
			ForumManager forumManager) {
		super(application, dbExecutor, lifecycleManager, db, androidExecutor);
		this.identityManager = identityManager;
		this.userIdentityManager = userIdentityManager;
		this.forumManager = forumManager;

		// Carica i dati del profilo locale all'avvio
		loadProfile();
	}

	public LiveData<AJN_AppUserIdentity> getUserIdentity() {
		return userIdentityLiveData;
	}

	public LiveData<Integer> getContributorForumCount() {
		return contributorForumCount;
	}

	public void loadProfile() {
		// Esegue la lettura nel thread del Database in background
		runOnDbThread(() -> {
			try {
				// 1. Ottiene l'identità dell'utente locale di Briar
				LocalAuthor localAuthor = identityManager.getLocalAuthor();

				AJN_AppUserIdentity userIdentity =
						userIdentityManager.getUserIdentity(localAuthor);
				int contributedForums = countContributorForums(localAuthor);

				userIdentityLiveData.postValue(userIdentity);
				contributorForumCount.postValue(contributedForums);
			} catch (DbException e) {
				handleException(e);
			}
		});
	}

	private int countContributorForums(LocalAuthor localAuthor)
			throws DbException {
		int count = 0;
		for (Forum forum : forumManager.getForums()) {
			for (ForumPostHeader header :
					forumManager.getPostHeaders(forum.getId())) {
				if (header.getAuthor().getId().equals(localAuthor.getId())) {
					count++;
					break;
				}
			}
		}
		return count;
	}
}