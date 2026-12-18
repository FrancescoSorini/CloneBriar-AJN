package org.briarproject.briar.android.account;

import android.app.Application;
import android.content.Context;

import org.briarproject.android.dontkillmelib.DozeHelper;
import org.briarproject.bramble.api.account.AccountManager;
import org.briarproject.bramble.api.crypto.PasswordStrengthEstimator;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.test.BrambleMockTestCase;
import org.briarproject.bramble.test.ImmediateExecutor;
import org.briarproject.bramble.api.identity.LocalAuthor;
import org.briarproject.briar.api.identity.AJN_ChannelProfile;
import org.briarproject.briar.api.identity.AJN_UserIdentityManager;
import org.briarproject.briar.android.account.SetupViewModel.State;
import org.jmock.Expectations;
import org.jmock.imposters.ByteBuddyClassImposteriser;
import org.junit.Rule;
import org.junit.Test;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import static junit.framework.Assert.assertEquals;
import static org.briarproject.bramble.api.identity.AuthorConstants.MAX_AUTHOR_NAME_LENGTH;
import static org.briarproject.bramble.test.TestUtils.getLocalAuthor;
import static org.briarproject.bramble.util.StringUtils.getRandomString;
import static org.briarproject.briar.android.account.SetupViewModel.State.CREATED;
import static org.briarproject.briar.android.viewmodel.LiveEventTestUtil.getOrAwaitValue;

public class SetupViewModelTest extends BrambleMockTestCase {

	@Rule
	public final InstantTaskExecutorRule testRule =
			new InstantTaskExecutorRule();

	private final String authorName = getRandomString(MAX_AUTHOR_NAME_LENGTH);
	private final String password = getRandomString(10);

	private final Application app;
	private final Context appContext;
	private final AccountManager accountManager;
	private final IdentityManager identityManager;
	private final AJN_UserIdentityManager userIdentityManager;
	private final DozeHelper dozeHelper;

	public SetupViewModelTest() {
		context.setImposteriser(ByteBuddyClassImposteriser.INSTANCE);
		app = context.mock(Application.class);
		appContext = context.mock(Context.class);
		accountManager = context.mock(AccountManager.class);
		identityManager = context.mock(IdentityManager.class);
		userIdentityManager = context.mock(AJN_UserIdentityManager.class);
		dozeHelper = context.mock(DozeHelper.class);
	}

	@Test
	public void testCreateAccount() throws Exception {
		context.checking(new Expectations() {{
			oneOf(accountManager).accountExists();
			will(returnValue(false));
			allowing(dozeHelper).needToShowDoNotKillMeFragment(app);
			allowing(app).getApplicationContext();
			will(returnValue(appContext));
			allowing(appContext).getPackageManager();

			// Create the account
			oneOf(accountManager).createAccount(authorName, password);
			will(returnValue(true));
			LocalAuthor localAuthor = getLocalAuthor();
			oneOf(identityManager).getLocalAuthor();
			will(returnValue(localAuthor));
			oneOf(userIdentityManager).createLocalIdentityProfile(
					localAuthor.getId(), AJN_ChannelProfile.CENSORSHIP_B);
		}});

		SetupViewModel viewModel = new SetupViewModel(app,
				accountManager,
					identityManager,
					userIdentityManager,
				new ImmediateExecutor(),
				context.mock(PasswordStrengthEstimator.class),
				dozeHelper);

		viewModel.setAuthorName(authorName);
		viewModel.setChannelProfile(AJN_ChannelProfile.CENSORSHIP_B);
		viewModel.setPassword(password);

		State state = getOrAwaitValue(viewModel.getState());
		assertEquals(CREATED, state);
	}
}
