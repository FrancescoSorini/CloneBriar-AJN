package org.briarproject.briar.android.contact.ajndiscover;

import android.app.Application;
import android.os.Bundle;
import android.widget.TextView;

import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.test.BrambleMockTestCase;
import org.briarproject.briar.R;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import static android.content.DialogInterface.BUTTON_NEGATIVE;
import static android.content.DialogInterface.BUTTON_POSITIVE;
import static android.os.Looper.getMainLooper;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class, qualifiers = "en")
public class AJN_ContactRequestDialogFragmentTest extends BrambleMockTestCase {

	@Test
	public void testNewInstanceBundlesArgumentsCorrectly() {
		// Verifica che newInstance impacchetti correttamente alias, messaggio e ruolo negli argomenti del Fragment
		String alias = "Alice";
		String message = "Ciao! Vuoi aggiungermi?";
		AJN_Role role = AJN_Role.TRUSTED;

		AJN_ContactRequestDialogFragment fragment =
				AJN_ContactRequestDialogFragment.newInstance("request-1", alias, message, role);

		Bundle args = fragment.getArguments();
		assertNotNull(args);
		assertEquals(alias, args.getString("alias"));
		assertEquals(message, args.getString("message"));
		assertEquals(role.name(), args.getString("role"));
		assertEquals("request-1", args.getString(AJN_ContactRequestDialogFragment.REQUEST_ID));
	}

	@Test
	public void testNewInstanceWithNullRole() {
		// Verifica che newInstance gestisca correttamente un ruolo nullo (ruolo non ancora dichiarato)
		String alias = "Bob";
		String message = "Richiesta da Bob";

		AJN_ContactRequestDialogFragment fragment =
				AJN_ContactRequestDialogFragment.newInstance("request-1", alias, message, null);

		Bundle args = fragment.getArguments();
		assertNotNull(args);
		assertEquals(alias, args.getString("alias"));
		assertEquals(message, args.getString("message"));
		assertNull(args.getString("role"));
	}

	// Verifica che il dialog mostri i dati e comunichi l'accettazione al chiamante.
	@Test
	public void testAcceptReportsConsentAndShowsDeclaredRole() {
		AppCompatActivity activity = createActivity();
		Boolean[] result = listenForResult(activity);
		AJN_ContactRequestDialogFragment fragment =
				AJN_ContactRequestDialogFragment.newInstance(
						"request-1", "Alice", "Ciao!", AJN_Role.TRUSTED);
		fragment.showNow(activity.getSupportFragmentManager(), "request");

		AlertDialog dialog = (AlertDialog) fragment.requireDialog();
		TextView body = dialog.findViewById(android.R.id.message);
		assertNotNull(body);
		assertEquals(activity.getString(R.string.ajn_contact_request_body,
				activity.getString(R.string.ajn_discover_role_declared, "TRUSTED"),
				"Alice", "Ciao!"), body.getText().toString());
		assertTrue(body.getText().toString().contains("not community-verified"));
		assertNull(result[0]);
		dialog.getButton(BUTTON_POSITIVE).performClick();
		shadowOf(getMainLooper()).idle();
		assertEquals(Boolean.TRUE, result[0]);
	}

	// Verifica che il ruolo assente sia mostrato come tale e che il rifiuto sia comunicato.
	@Test
	public void testRejectReportsDecisionAndShowsMissingRole() {
		AppCompatActivity activity = createActivity();
		Boolean[] result = listenForResult(activity);
		AJN_ContactRequestDialogFragment fragment =
				AJN_ContactRequestDialogFragment.newInstance("request-1", "Bob", "Salve", null);
		fragment.showNow(activity.getSupportFragmentManager(), "request");

		AlertDialog dialog = (AlertDialog) fragment.requireDialog();
		TextView body = dialog.findViewById(android.R.id.message);
		assertNotNull(body);
		assertEquals(activity.getString(R.string.ajn_contact_request_body,
				activity.getString(R.string.ajn_discover_role_not_declared),
				"Bob", "Salve"), body.getText().toString());
		dialog.getButton(BUTTON_NEGATIVE).performClick();
		shadowOf(getMainLooper()).idle();
		assertEquals(Boolean.FALSE, result[0]);
	}

	// Verifica che annullare il dialog non venga interpretato come consenso.
	@Test
	public void testCancelReportsRejection() {
		AppCompatActivity activity = createActivity();
		Boolean[] result = listenForResult(activity);
		AJN_ContactRequestDialogFragment fragment =
				AJN_ContactRequestDialogFragment.newInstance("request-1", "Bob", "Salve", null);
		fragment.showNow(activity.getSupportFragmentManager(), "request");

		assertTrue(fragment.requireDialog().isShowing());
		fragment.requireDialog().cancel();
		shadowOf(getMainLooper()).idle();
		assertEquals(Boolean.FALSE, result[0]);
	}

	@Test
	public void testDecisionIncludesRequestId() {
		AppCompatActivity activity = createActivity();
		String[] id = {null};
		activity.getSupportFragmentManager().setFragmentResultListener(
				"ajn_contact_request_result", activity,
				(key, bundle) -> id[0] =
						bundle.getString(AJN_ContactRequestDialogFragment.REQUEST_ID));
		AJN_ContactRequestDialogFragment fragment =
				AJN_ContactRequestDialogFragment.newInstance(
						"request-unique", "Bob", "Salve", null);
		fragment.showNow(activity.getSupportFragmentManager(), "request");
		((AlertDialog) fragment.requireDialog()).getButton(BUTTON_POSITIVE).performClick();
		shadowOf(getMainLooper()).idle();
		assertEquals("request-unique", id[0]);
	}

	private AppCompatActivity createActivity() {
		ActivityController<AppCompatActivity> controller =
				Robolectric.buildActivity(AppCompatActivity.class);
		controller.get().setTheme(R.style.BriarTheme);
		return controller.create().start().resume().get();
	}

	private Boolean[] listenForResult(AppCompatActivity activity) {
		Boolean[] result = {null};
		activity.getSupportFragmentManager().setFragmentResultListener(
				"ajn_contact_request_result", activity,
				(key, bundle) -> result[0] =
						bundle.getBoolean(AJN_ContactRequestDialogFragment.ACCEPTED));
		return result;
	}
}
