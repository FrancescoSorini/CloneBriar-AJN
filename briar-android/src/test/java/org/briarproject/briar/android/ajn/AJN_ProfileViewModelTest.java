package org.briarproject.briar.android.ajn;

import android.app.Application;

import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.db.TransactionManager;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.identity.LocalAuthor;
import org.briarproject.bramble.api.lifecycle.LifecycleManager;
import org.briarproject.bramble.api.system.AndroidExecutor;
import org.briarproject.briar.api.forum.ForumManager;
import org.briarproject.bramble.test.BrambleMockTestCase;
import org.briarproject.bramble.test.ImmediateExecutor;
import org.briarproject.briar.api.identity.AJN_AppUserIdentity;
import org.briarproject.briar.api.identity.AJN_ChannelProfile;
import org.briarproject.briar.api.identity.AJN_UserIdentityManager;
import org.jmock.Expectations;
import org.jmock.imposters.ByteBuddyClassImposteriser;
import org.junit.Rule;
import org.junit.Test;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import java.util.Collections;

import static org.briarproject.bramble.test.TestUtils.getLocalAuthor;
import static org.briarproject.briar.android.viewmodel.LiveDataTestUtil.getOrAwaitValue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class AJN_ProfileViewModelTest extends BrambleMockTestCase {
	@Rule
	public final InstantTaskExecutorRule testRule =
			new InstantTaskExecutorRule();

	private final Application app;
	private final LifecycleManager lifecycleManager =
			context.mock(LifecycleManager.class);
	private final TransactionManager db = context.mock(TransactionManager.class);
	private final AndroidExecutor androidExecutor =
			context.mock(AndroidExecutor.class);
	private final IdentityManager identityManager =
			context.mock(IdentityManager.class);
	private final AJN_UserIdentityManager userIdentityManager =
			context.mock(AJN_UserIdentityManager.class);
	private final ForumManager forumManager = context.mock(ForumManager.class);

	public AJN_ProfileViewModelTest() {
		context.setImposteriser(ByteBuddyClassImposteriser.INSTANCE);
		app = context.mock(Application.class);
	}

	@Test
	public void testLoadsLocalProfileOnConstruction() throws Exception {
		LocalAuthor localAuthor = getLocalAuthor();
		AJN_AppUserIdentity expected = new AJN_AppUserIdentity(localAuthor,
				AJN_ChannelProfile.EMERGENCY_A, false, null);
		context.checking(new Expectations() {{
			oneOf(lifecycleManager).waitForDatabase();
			oneOf(identityManager).getLocalAuthor();
			will(returnValue(localAuthor));
			oneOf(userIdentityManager).getUserIdentity(localAuthor);
			will(returnValue(expected));
			oneOf(forumManager).getForums();
			will(returnValue(Collections.emptyList()));
		}});

		AJN_ProfileViewModel viewModel = createViewModel();
		assertSame(expected, getOrAwaitValue(viewModel.getUserIdentity()));
		assertEquals(0, (int) getOrAwaitValue(
				viewModel.getContributorForumCount()));
	}

	@Test
	public void testDatabaseExceptionIsHandled() throws Exception {
		DbException exception = new DbException();
		LocalAuthor localAuthor = getLocalAuthor();
		context.checking(new Expectations() {{
			oneOf(lifecycleManager).waitForDatabase();
			oneOf(identityManager).getLocalAuthor();
			will(returnValue(localAuthor));
			oneOf(userIdentityManager).getUserIdentity(localAuthor);
			will(throwException(exception));
			allowing(androidExecutor).runOnUiThread(with(any(Runnable.class)));
		}});

		AJN_ProfileViewModel viewModel = createViewModel();
		// The failed read is reported through handleException; no profile is posted.
		assertNull(viewModel.getUserIdentity().getValue());
	}

	private AJN_ProfileViewModel createViewModel() {
		return new AJN_ProfileViewModel(app, new ImmediateExecutor(),
				lifecycleManager, db, androidExecutor, identityManager,
				userIdentityManager, forumManager);
	}
}
