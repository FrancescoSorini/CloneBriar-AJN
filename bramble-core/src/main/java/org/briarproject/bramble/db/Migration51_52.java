package org.briarproject.bramble.db;

import org.briarproject.bramble.api.db.DbException;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;

import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;
import static org.briarproject.bramble.db.JdbcUtils.tryToClose;

/** Separates AJN topics from their associated Briar forums. */
class Migration51_52 implements Migration<Connection> {

	private static final Logger LOG = getLogger(Migration51_52.class.getName());

	private final DatabaseTypes dbTypes;

	Migration51_52(DatabaseTypes dbTypes) {
		this.dbTypes = dbTypes;
	}

	@Override
	public int getStartVersion() {
		return 51;
	}

	@Override
	public int getEndVersion() {
		return 52;
	}

	@Override
	public void migrate(Connection txn) throws DbException {
		Statement s = null;
		try {
			s = txn.createStatement();
			s.execute("ALTER TABLE ajn_topic_subscriptions"
					+ " RENAME TO ajn_topic_subscriptions_legacy");
			s.execute("ALTER TABLE ajn_topics RENAME TO ajn_topics_legacy");
			s.execute(dbTypes.replaceTypes("CREATE TABLE ajn_topics"
					+ " (topicId _HASH NOT NULL,"
					+ " communityId _HASH NOT NULL,"
					+ " name _STRING NOT NULL,"
					+ " description _STRING NOT NULL,"
					+ " creatorId _HASH NOT NULL,"
					+ " createdAt BIGINT NOT NULL,"
					+ " status INT NOT NULL,"
					+ " PRIMARY KEY (topicId))"));
			s.execute("INSERT INTO ajn_topics"
					+ " (topicId, communityId, name, description, creatorId,"
					+ " createdAt, status)"
					+ " SELECT topicId, communityId, name, description, authorId,"
					+ " createdAt, status FROM ajn_topics_legacy");
			s.execute(dbTypes.replaceTypes("CREATE TABLE ajn_topic_forums"
					+ " (forumGroupId _HASH NOT NULL,"
					+ " topicId _HASH NOT NULL,"
					+ " PRIMARY KEY (forumGroupId),"
					+ " FOREIGN KEY (topicId)"
					+ " REFERENCES ajn_topics (topicId)"
					+ " ON DELETE CASCADE,"
					+ " FOREIGN KEY (forumGroupId)"
					+ " REFERENCES groups (groupId)"
					+ " ON DELETE CASCADE)"));
			s.execute("INSERT INTO ajn_topic_forums (forumGroupId, topicId)"
					+ " SELECT forumGroupId, topicId FROM ajn_topics_legacy");
			s.execute(dbTypes.replaceTypes("CREATE TABLE ajn_topic_subscriptions"
					+ " (forumGroupId _HASH NOT NULL,"
					+ " state INT NOT NULL,"
					+ " joinedAt BIGINT NOT NULL,"
					+ " PRIMARY KEY (forumGroupId),"
					+ " FOREIGN KEY (forumGroupId)"
					+ " REFERENCES ajn_topic_forums (forumGroupId)"
					+ " ON DELETE CASCADE)"));
			s.execute("INSERT INTO ajn_topic_subscriptions"
					+ " (forumGroupId, state, joinedAt)"
					+ " SELECT t.forumGroupId, sub.state, sub.joinedAt"
					+ " FROM ajn_topic_subscriptions_legacy sub"
					+ " JOIN ajn_topics_legacy t ON sub.topicId = t.topicId");
			s.execute("DROP TABLE ajn_topic_subscriptions_legacy");
			s.execute("DROP TABLE ajn_topics_legacy");
		} catch (SQLException e) {
			tryToClose(s, LOG, WARNING);
			throw new DbException(e);
		}
	}
}
