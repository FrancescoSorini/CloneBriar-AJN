package org.briarproject.briar.android.account;

import android.app.Application;

import org.briarproject.android.dontkillmelib.DozeHelper;
import org.briarproject.bramble.api.account.AccountManager;
import org.briarproject.bramble.api.crypto.PasswordStrengthEstimator;
import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.lifecycle.IoExecutor;
import org.briarproject.briar.api.identity.AJN_ChannelProfile;
import org.briarproject.briar.api.identity.AJN_UserIdentityManager;
import org.briarproject.briar.android.viewmodel.LiveEvent;
import org.briarproject.briar.android.viewmodel.MutableLiveEvent;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.util.concurrent.Executor;
import java.util.logging.Logger;

import javax.inject.Inject;

import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import static java.util.logging.Logger.getLogger;
import static org.briarproject.briar.android.account.SetupViewModel.State.AUTHOR_NAME;
import static org.briarproject.briar.android.account.SetupViewModel.State.CHANNEL_PROFILE;
import static org.briarproject.briar.android.account.SetupViewModel.State.CREATED;
import static org.briarproject.briar.android.account.SetupViewModel.State.DOZE;
import static org.briarproject.briar.android.account.SetupViewModel.State.FAILED;
import static org.briarproject.briar.android.account.SetupViewModel.State.SET_PASSWORD;

@MethodsNotNullByDefault
@ParametersNotNullByDefault
class SetupViewModel extends AndroidViewModel {
	enum State {AUTHOR_NAME, CHANNEL_PROFILE, SET_PASSWORD, DOZE, CREATED, FAILED}

	private static final Logger LOG =
			getLogger(SetupActivity.class.getName());

	@Nullable
	private String authorName, password;
	@Nullable
	private AJN_ChannelProfile channelProfile;
	private boolean accountCreated;
	private final MutableLiveEvent<State> state = new MutableLiveEvent<>();
	private final MutableLiveData<Boolean> isCreatingAccount =
			new MutableLiveData<>(false);

	private final AccountManager accountManager;
	private final IdentityManager identityManager;
	private final AJN_UserIdentityManager userIdentityManager;
	private final Executor ioExecutor;
	private final PasswordStrengthEstimator strengthEstimator;
	private final DozeHelper dozeHelper;

	@Inject
	SetupViewModel(Application app,
			AccountManager accountManager,
			IdentityManager identityManager,
			AJN_UserIdentityManager userIdentityManager,
			@IoExecutor Executor ioExecutor,
			PasswordStrengthEstimator strengthEstimator,
			DozeHelper dozeHelper) {
		super(app);
		this.accountManager = accountManager;
		this.identityManager = identityManager;
		this.userIdentityManager = userIdentityManager;
		this.ioExecutor = ioExecutor;
		this.strengthEstimator = strengthEstimator;
		this.dozeHelper = dozeHelper;

		ioExecutor.execute(() -> {
			if (accountManager.accountExists()) {
				throw new AssertionError();
			} else {
				state.postEvent(AUTHOR_NAME);
			}
		});
	}

	LiveEvent<State> getState() {
		return state;
	}

	LiveData<Boolean> getIsCreatingAccount() {
		return isCreatingAccount;
	}

	void setAuthorName(String authorName) {
		this.authorName = authorName;
		state.setEvent(CHANNEL_PROFILE);
	}

	void setChannelProfile(AJN_ChannelProfile channelProfile) {
		this.channelProfile = channelProfile;
		state.setEvent(SET_PASSWORD);
	}

	void setPassword(String password) {
		if (authorName == null) throw new IllegalStateException();
		this.password = password;
		if (needToShowDozeFragment()) {
			state.setEvent(DOZE);
		} else {
			createAccount();
		}
	}

	float estimatePasswordStrength(String password) {
		return strengthEstimator.estimateStrength(password);
	}

	boolean needToShowDozeFragment() {
		return dozeHelper.needToShowDoNotKillMeFragment(getApplication());
	}

	void dozeExceptionConfirmed() {
		createAccount();
	}

	private void createAccount() {
		if (authorName == null) throw new IllegalStateException();
		if (password == null) throw new IllegalStateException();
		AJN_ChannelProfile profile = channelProfile;
		if (profile == null) throw new IllegalStateException();
		isCreatingAccount.setValue(true);
		ioExecutor.execute(() -> {
			try {
				if (!accountCreated) {
					if (!accountManager.createAccount(authorName, password)) {
						LOG.warning("Failed to create account");
						state.postEvent(FAILED);
						return;
					}
					accountCreated = true;
				}
				userIdentityManager.createLocalIdentityProfile(
						identityManager.getLocalAuthor().getId(),
						profile);
				LOG.info("Created account");
				state.postEvent(CREATED);
			} catch (DbException e) {
				LOG.log(java.util.logging.Level.WARNING,
						"Failed to create account or save channel profile", e);
				state.postEvent(FAILED);
			} finally {
				isCreatingAccount.postValue(false);
			}
		});
	}
}
