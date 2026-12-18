package org.briarproject.briar.api.identity;

import org.briarproject.bramble.test.BrambleTestCase;
import org.junit.Test;

import static org.briarproject.bramble.test.TestUtils.getAuthor;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

public class AJN_AppUserIdentityTest extends BrambleTestCase {

	@Test
	public void testCommunityKeyIsDefensivelyCopied() {
		byte[] key = {1, 2, 3};
		AJN_AppUserIdentity identity = new AJN_AppUserIdentity(getAuthor(),
				AJN_ChannelProfile.CENSORSHIP_B, false, key);

		key[0] = 4;
		assertArrayEquals(new byte[]{1, 2, 3},
				identity.getCommunityPublicKey());

		byte[] returnedKey = identity.getCommunityPublicKey();
		returnedKey[1] = 4;
		assertArrayEquals(new byte[]{1, 2, 3},
				identity.getCommunityPublicKey());
	}

	@Test
	public void testEmergencyProfileHasNoCommunityKeyByDefault() {
		AJN_AppUserIdentity identity = new AJN_AppUserIdentity(getAuthor(),
				AJN_ChannelProfile.EMERGENCY_A, false, null);

		assertFalse(identity.isVerifiedInPerson());
		assertNull(identity.getCommunityPublicKey());
	}
}
