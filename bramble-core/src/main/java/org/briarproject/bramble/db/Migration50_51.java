package org.briarproject.bramble.db;

import org.briarproject.bramble.api.db.DbException;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;

import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;
import static org.briarproject.bramble.db.JdbcUtils.tryToClose;

class Migration50_51 implements Migration<Connection> {

	private static final Logger LOG =
			getLogger(Migration50_51.class.getName());

	private final DatabaseTypes dbTypes;

	Migration50_51(DatabaseTypes dbTypes) {
		this.dbTypes = dbTypes;
	}

	@Override
	public int getStartVersion() {
		return 50;
	}

	@Override
	public int getEndVersion() {
		return 51;
	}

	@Override
	public void migrate(Connection txn) throws DbException {
		Statement s = null;
		try {
			s = txn.createStatement();
			s.executeUpdate(dbTypes.replaceTypes(
					"CREATE TABLE user_profile_identity"
							+ " (authorId _HASH NOT NULL,"
							+ " channel_profile _STRING NOT NULL,"
							+ " is_verified_in_person BOOLEAN"
							+ " NOT NULL,"
							+ " community_public_key _BINARY,"
							+ " PRIMARY KEY (authorId))"));
			if (hasLegacyScoresTable(txn)) {
				s.executeUpdate("INSERT INTO user_profile_identity"
						+ " (authorId, channel_profile,"
						+ " is_verified_in_person)"
						+ " SELECT authorId, 'EMERGENCY_A', FALSE"
						+ " FROM ajn_scores");
				s.execute("DROP TABLE ajn_scores");
			}
			s.close();
		} catch (SQLException e) {
			tryToClose(s, LOG, WARNING);
			throw new DbException(e);
		}
	}

	private boolean hasLegacyScoresTable(Connection txn) throws SQLException {
		DatabaseMetaData metadata = txn.getMetaData();
		ResultSet tables = null;
		try {
			tables = metadata.getTables(null, null, null,
					new String[]{"TABLE"});
			while (tables.next()) {
				if ("ajn_scores".equalsIgnoreCase(
						tables.getString("TABLE_NAME"))) return true;
			}
			return false;
		} finally {
			tryToClose(tables, LOG, WARNING);
		}
	}
}
