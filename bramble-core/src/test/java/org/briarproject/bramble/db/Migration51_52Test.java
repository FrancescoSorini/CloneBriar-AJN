package org.briarproject.bramble.db;

import org.junit.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.briarproject.bramble.test.TestUtils.getRandomId;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class Migration51_52Test {

	@Test
	public void testPreservesTopicIdsForumsAndSubscriptions() throws Exception {
		Connection connection = DriverManager.getConnection(
				"jdbc:h2:mem:" + UUID.randomUUID().toString());
		assertMigratesExistingData(connection);
	}

	@Test
	public void testPreservesTopicIdsForumsAndSubscriptionsOnHyperSql()
			throws Exception {
		Connection connection = DriverManager.getConnection(
				"jdbc:hsqldb:mem:" + UUID.randomUUID().toString(), "SA", "");
		assertMigratesExistingData(connection);
	}

	private void assertMigratesExistingData(Connection connection)
			throws Exception {
		byte[] topicId = getRandomId();
		byte[] communityId = getRandomId();
		byte[] forumGroupId = getRandomId();
		byte[] creatorId = getRandomId();
		try {
			createSchema51(connection);
			insertSchema51Data(connection, topicId, communityId, forumGroupId,
					creatorId);

			DatabaseTypes types = new DatabaseTypes("BINARY(32)", "BINARY(32)",
					"BINARY", "INT NOT NULL AUTO_INCREMENT", "VARCHAR(1024)");
			new Migration51_52(types).migrate(connection);

			try (Statement s = connection.createStatement();
					ResultSet rs = s.executeQuery("SELECT topicId, creatorId"
							+ " FROM ajn_topics")) {
				org.junit.Assert.assertTrue(rs.next());
				assertArrayEquals(topicId, rs.getBytes(1));
				assertArrayEquals(creatorId, rs.getBytes(2));
				org.junit.Assert.assertFalse(rs.next());
			}
			try (PreparedStatement ps = connection.prepareStatement(
					"SELECT forumGroupId FROM ajn_topic_forums WHERE topicId = ?")) {
				ps.setBytes(1, topicId);
				try (ResultSet rs = ps.executeQuery()) {
					org.junit.Assert.assertTrue(rs.next());
					assertArrayEquals(forumGroupId, rs.getBytes(1));
					org.junit.Assert.assertFalse(rs.next());
				}
			}
			try (PreparedStatement ps = connection.prepareStatement(
					"SELECT state, joinedAt FROM ajn_topic_subscriptions"
							+ " WHERE forumGroupId = ?")) {
				ps.setBytes(1, forumGroupId);
				try (ResultSet rs = ps.executeQuery()) {
					org.junit.Assert.assertTrue(rs.next());
					assertEquals(2, rs.getInt(1));
					assertEquals(456L, rs.getLong(2));
					org.junit.Assert.assertFalse(rs.next());
				}
			}
		} finally {
			connection.close();
		}
	}

	private void createSchema51(Connection connection) throws Exception {
		try (Statement s = connection.createStatement()) {
			s.execute("CREATE TABLE groups (groupId BINARY(32) NOT NULL"
					+ " PRIMARY KEY)");
			s.execute("CREATE TABLE ajn_topics (topicId BINARY(32) NOT NULL,"
					+ " communityId BINARY(32) NOT NULL, name VARCHAR(1024) NOT NULL,"
					+ " description VARCHAR(1024) NOT NULL, authorId BINARY(32) NOT NULL,"
					+ " createdAt BIGINT NOT NULL, status INT NOT NULL,"
					+ " accessRules INT NOT NULL, forumGroupId BINARY(32) NOT NULL"
					+ " UNIQUE, PRIMARY KEY (topicId),"
					+ " FOREIGN KEY (forumGroupId) REFERENCES groups (groupId)"
					+ " ON DELETE CASCADE)");
			s.execute("CREATE TABLE ajn_topic_subscriptions"
					+ " (topicId BINARY(32) NOT NULL, state INT NOT NULL,"
					+ " joinedAt BIGINT NOT NULL, PRIMARY KEY (topicId),"
					+ " FOREIGN KEY (topicId) REFERENCES ajn_topics (topicId)"
					+ " ON DELETE CASCADE)");
		}
	}

	private void insertSchema51Data(Connection connection, byte[] topicId,
			byte[] communityId, byte[] forumGroupId, byte[] creatorId)
			throws Exception {
		try (PreparedStatement ps = connection.prepareStatement(
				"INSERT INTO groups (groupId) VALUES (?)")) {
			ps.setBytes(1, forumGroupId);
			ps.executeUpdate();
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"INSERT INTO ajn_topics (topicId, communityId, name, description,"
						+ " authorId, createdAt, status, accessRules, forumGroupId)"
						+ " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
			ps.setBytes(1, topicId);
			ps.setBytes(2, communityId);
			ps.setString(3, "Topic");
			ps.setString(4, "Description");
			ps.setBytes(5, creatorId);
			ps.setLong(6, 123L);
			ps.setInt(7, 0);
			ps.setInt(8, 1);
			ps.setBytes(9, forumGroupId);
			ps.executeUpdate();
		}
		try (PreparedStatement ps = connection.prepareStatement(
				"INSERT INTO ajn_topic_subscriptions"
						+ " (topicId, state, joinedAt) VALUES (?, ?, ?)")) {
			ps.setBytes(1, topicId);
			ps.setInt(2, 2);
			ps.setLong(3, 456L);
			ps.executeUpdate();
		}
	}
}
