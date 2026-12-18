package org.briarproject.briar.api.identity;

import org.briarproject.bramble.api.identity.Author;
import org.briarproject.bramble.api.identity.AuthorId;
import org.briarproject.nullsafety.NotNullByDefault;

import javax.annotation.Nullable;
import javax.annotation.concurrent.ThreadSafe;

@ThreadSafe
@NotNullByDefault
public class AJN_AppUserIdentity {

	private final Author author;
	private final AJN_ChannelProfile channelProfile;
	private final boolean verifiedInPerson;
	@Nullable
	private final byte[] communityPublicKey;

	public AJN_AppUserIdentity(Author author, AJN_ChannelProfile channelProfile,
			boolean verifiedInPerson, @Nullable byte[] communityPublicKey) {
		this.author = author;
		this.channelProfile = channelProfile;
		this.verifiedInPerson = verifiedInPerson;
		this.communityPublicKey = communityPublicKey == null ? null :
				communityPublicKey.clone();
	}

	public Author getAuthor() {
		return author;
	}

	public AuthorId getId() {
		return author.getId();
	}

	public String getName() {
		return author.getName();
	}

	public AJN_ChannelProfile getChannelProfile() {
		return channelProfile;
	}

	public boolean isVerifiedInPerson() {
		return verifiedInPerson;
	}

	@Nullable
	public byte[] getCommunityPublicKey() {
		return communityPublicKey == null ? null : communityPublicKey.clone();
	}
}
