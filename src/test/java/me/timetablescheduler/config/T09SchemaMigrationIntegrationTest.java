package me.timetablescheduler.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class T09SchemaMigrationIntegrationTest {

	@TempDir
	Path temporaryDirectory;

	@Test
	void 시간_변경_마이그레이션을_반복해도_기존_이벤트와_변경_예약이_유지된다() throws Exception {
		Path databasePath = temporaryDirectory.resolve("reschedule");
		기존_형식_DB_생성(databasePath);
		var migration = new ClassPathResource("db/migration/add-recommendation-reschedule.sql");
		try (Connection connection = 연결_설정(databasePath)) {
			ScriptUtils.executeSqlScript(connection, migration);
			SQL_실행(connection, """
				UPDATE recommendation SET pending_reschedule_start_at = TIMESTAMP '2026-10-22 19:30:00',
				    pending_reschedule_etag = 'test-revision', schedule_revision = 'operation-1' WHERE id = 19
				""");
		}
		try (Connection restarted = 연결_설정(databasePath)) {
			ScriptUtils.executeSqlScript(restarted, migration);
			try (Statement statement = restarted.createStatement();
				 ResultSet row = statement.executeQuery("SELECT * FROM recommendation WHERE id = 19")) {
				assertThat(row.next()).isTrue();
				assertThat(row.getString("status")).isEqualTo("SYNCED");
				assertThat(row.getString("google_event_id")).isEqualTo("existing-event-id");
				assertThat(row.getObject("rescheduled_start_at")).isNull();
				assertThat(row.getTimestamp("pending_reschedule_start_at").toLocalDateTime().getMinute()).isEqualTo(30);
				assertThat(row.getString("pending_reschedule_etag")).isEqualTo("test-revision");
				assertThat(row.getString("schedule_revision")).isEqualTo("operation-1");
			}
		}
	}

	@Test
	void 추천_적합도_마이그레이션을_반복해도_기존_행과_신규_점수가_유지된다() throws Exception {
		Path databasePath = temporaryDirectory.resolve("recommendation-fit-score");
		기존_형식_DB_생성(databasePath);
		var migration = new ClassPathResource("db/migration/add-recommendation-fit-score.sql");
		try (Connection connection = 연결_설정(databasePath)) {
			ScriptUtils.executeSqlScript(connection, migration);
			SQL_실행(connection, "INSERT INTO recommendation (id, task_id, status, fit_score) VALUES (20, 11, 'PROPOSED', 91.4)");
		}
		try (Connection restarted = 연결_설정(databasePath)) {
			ScriptUtils.executeSqlScript(restarted, migration);
			try (Statement statement = restarted.createStatement();
				 ResultSet rows = statement.executeQuery("SELECT id, status, google_event_id, fit_score FROM recommendation ORDER BY id")) {
				assertThat(rows.next()).isTrue();
				assertThat(rows.getLong("id")).isEqualTo(19L);
				assertThat(rows.getString("status")).isEqualTo("SYNCED");
				assertThat(rows.getString("google_event_id")).isEqualTo("existing-event-id");
				assertThat(rows.getObject("fit_score")).isNull();
				assertThat(rows.next()).isTrue();
				assertThat(rows.getLong("id")).isEqualTo(20L);
				assertThat(rows.getBigDecimal("fit_score")).isEqualByComparingTo("91.4");
				assertThat(rows.next()).isFalse();
			}
		}
	}

	@Test
	void 기존_파일_DB에_T09_열을_비파괴적으로_추가하고_재시작_후에도_기존_행을_보존한다() throws Exception {
		Path databasePath = temporaryDirectory.resolve("legacy-t09");
		기존_형식_DB_생성(databasePath);

		try (Connection connection = 연결_설정(databasePath)) {
			마이그레이션_적용(connection);
			마이그레이션_적용(connection);

			try (Statement statement = connection.createStatement();
				 ResultSet task = statement.executeQuery("""
					 SELECT id, user_id, preferred_date, preferred_time_range, status,
					        date_required, time_required, preferred_start_time
					 FROM task WHERE id = 11
					 """)) {
				assertThat(task.next()).isTrue();
				assertThat(task.getLong("id")).isEqualTo(11L);
				assertThat(task.getLong("user_id")).isEqualTo(7L);
				assertThat(task.getDate("preferred_date")).isEqualTo(Date.valueOf("2026-10-22"));
				assertThat(task.getString("preferred_time_range")).isEqualTo("EVENING");
				assertThat(task.getString("status")).isEqualTo("SCHEDULED");
				assertThat(task.getObject("date_required")).isNull();
				assertThat(task.getObject("time_required")).isNull();
				assertThat(task.getObject("preferred_start_time")).isNull();
			}

			try (Statement statement = connection.createStatement();
				 ResultSet recommendation = statement.executeQuery("""
					 SELECT id, task_id, google_event_id, status, match_type
					 FROM recommendation WHERE id = 19
					 """)) {
				assertThat(recommendation.next()).isTrue();
				assertThat(recommendation.getLong("id")).isEqualTo(19L);
				assertThat(recommendation.getLong("task_id")).isEqualTo(11L);
				assertThat(recommendation.getString("google_event_id")).isEqualTo("existing-event-id");
				assertThat(recommendation.getString("status")).isEqualTo("SYNCED");
				assertThat(recommendation.getObject("match_type")).isNull();
			}

			assertThatThrownBy(() -> SQL_실행(connection,
				"UPDATE recommendation SET match_type = 'UNSUPPORTED' WHERE id = 19"))
				.isInstanceOf(SQLException.class);
		}

		try (Connection restartedConnection = 연결_설정(databasePath);
			 Statement statement = restartedConnection.createStatement();
			 ResultSet resultSet = statement.executeQuery("""
				 SELECT t.id, r.id, r.google_event_id, r.match_type
				 FROM task t JOIN recommendation r ON r.task_id = t.id
				 WHERE t.id = 11 AND r.id = 19
				 """)) {
			assertThat(resultSet.next()).isTrue();
			assertThat(resultSet.getLong(1)).isEqualTo(11L);
			assertThat(resultSet.getLong(2)).isEqualTo(19L);
			assertThat(resultSet.getString(3)).isEqualTo("existing-event-id");
			assertThat(resultSet.getObject(4)).isNull();
		}
	}

	@Test
	void 기존_ENUM과_검사식을_갱신하면_다른_연결에서도_추천과_취소_상태를_저장한다() throws Exception {
		Path databasePath = temporaryDirectory.resolve("legacy-recommendation");
		기존_형식_DB_생성(databasePath);
		try (Connection writer = 연결_설정(databasePath)) {
			try (Connection initializer = 연결_설정(databasePath)) {
				SQL_실행(initializer, """
					CREATE TABLE preference (
					    preferred_time_range VARCHAR(20) NOT NULL,
					    schedule_density VARCHAR(20) NOT NULL,
					    deadline_timing VARCHAR(20) NOT NULL,
					    CONSTRAINT ck_preference_time_range CHECK (preferred_time_range IN ('MORNING', 'LUNCH', 'AFTERNOON', 'EVENING', 'ANYTIME'))
					)
					""");
				SQL_실행(initializer, "CREATE TABLE timetable_slot (day_of_week VARCHAR(10) NOT NULL)");
				SQL_실행(initializer, "ALTER TABLE recommendation ADD COLUMN match_type VARCHAR(32)");
				SQL_실행(initializer, """
					ALTER TABLE recommendation ADD CONSTRAINT ck_recommendation_match_type
					CHECK (match_type IS NULL OR match_type IN ('EXACT', 'TIME_CHANGED', 'DATE_CHANGED', 'DATE_AND_TIME_CHANGED', 'GENERAL'))
					""");
				for (int attempt = 0; attempt < 2; attempt++) {
					마이그레이션_적용(initializer);
					ScriptUtils.executeSqlScript(initializer,
						new ClassPathResource("db/migration/add-recommendation-cancellation.sql"));
					ScriptUtils.executeSqlScript(initializer,
						new ClassPathResource("db/migration/repair-h2-enum-checks.sql"));
				}
			}
			SQL_실행(writer, "INSERT INTO preference VALUES ('EVENING', 'BALANCED', 'ASAP')");
			SQL_실행(writer, "UPDATE task SET status = 'CANCELED' WHERE id = 11");
			assertThatThrownBy(() -> SQL_실행(writer, "UPDATE task SET priority = 'INVALID' WHERE id = 11"))
				.isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23513"));
			SQL_실행(writer, "UPDATE recommendation SET status = 'CANCEL_PENDING', match_type = 'GENERAL' WHERE id = 19");
			SQL_실행(writer, "UPDATE recommendation SET status = 'CANCELED' WHERE id = 19");
			assertThatThrownBy(() -> SQL_실행(writer, "UPDATE recommendation SET status = 'UNSUPPORTED' WHERE id = 19"))
				.isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23513"));
			assertThatThrownBy(() -> SQL_실행(writer, "UPDATE recommendation SET match_type = 'UNSUPPORTED' WHERE id = 19"))
				.isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23513"));
		}
		try (Connection restarted = 연결_설정(databasePath);
			 Statement statement = restarted.createStatement();
			 ResultSet result = statement.executeQuery("""
				 SELECT t.id AS task_id, t.status AS task_status, r.status, r.match_type, r.google_event_id, r.google_calendar_id
				 FROM recommendation r JOIN task t ON t.id = r.task_id WHERE r.id = 19
				 """)) {
			assertThat(result.next()).isTrue();
			assertThat(result.getLong("task_id")).isEqualTo(11L);
			assertThat(result.getString("task_status")).isEqualTo("CANCELED");
			assertThat(result.getString("status")).isEqualTo("CANCELED");
			assertThat(result.getString("match_type")).isEqualTo("GENERAL");
			assertThat(result.getString("google_event_id")).isEqualTo("existing-event-id");
			assertThat(result.getString("google_calendar_id")).isEqualTo("existing-calendar-id");
			assertThat(result.next()).isFalse();
		}
	}

	private void 기존_형식_DB_생성(Path databasePath) throws SQLException {
		try (Connection connection = 연결_설정(databasePath); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE users (id BIGINT PRIMARY KEY)");
			statement.execute("""
				CREATE TABLE task (
				    id BIGINT PRIMARY KEY,
				    user_id BIGINT NOT NULL,
				    category VARCHAR(20) NOT NULL,
				    preferred_date DATE,
				    preferred_day_of_week VARCHAR(10),
				    preferred_time_range VARCHAR(20),
				    priority VARCHAR(10) NOT NULL,
				    status VARCHAR(20) NOT NULL,
				    CONSTRAINT ck_task_category CHECK (category IN ('STUDY', 'ASSIGNMENT', 'APPOINTMENT', 'PERSONAL')),
				    CONSTRAINT ck_task_preferred_day_of_week CHECK (preferred_day_of_week IS NULL OR preferred_day_of_week IN ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY')),
				    CONSTRAINT ck_task_preferred_time_range CHECK (preferred_time_range IS NULL OR preferred_time_range IN ('MORNING', 'LUNCH', 'AFTERNOON', 'EVENING', 'ANYTIME')),
				    CONSTRAINT ck_task_priority CHECK (priority IN ('HIGH', 'NORMAL', 'LOW')),
				    CONSTRAINT ck_task_status CHECK (status IN ('UNSCHEDULED', 'SCHEDULED', 'COMPLETED', 'CANCELED')),
				    CONSTRAINT fk_legacy_task_user FOREIGN KEY (user_id) REFERENCES users (id)
				)
				""");
			statement.execute("""
				CREATE TABLE recommendation (
				    id BIGINT PRIMARY KEY,
				    task_id BIGINT NOT NULL,
				    google_event_id VARCHAR(255),
				    google_calendar_id VARCHAR(255),
				    status ENUM('EXPIRED', 'PROPOSED', 'REJECTED', 'SELECTED', 'SYNCED', 'SYNC_FAILED') NOT NULL,
				    CONSTRAINT fk_legacy_recommendation_task FOREIGN KEY (task_id) REFERENCES task (id)
				)
				""");
			statement.execute("INSERT INTO users (id) VALUES (7)");
			statement.execute("""
				INSERT INTO task (id, user_id, category, preferred_date, preferred_day_of_week, preferred_time_range, priority, status)
				VALUES (11, 7, 'STUDY', DATE '2026-10-22', 'THURSDAY', 'EVENING', 'NORMAL', 'SCHEDULED')
				""");
			statement.execute("""
				INSERT INTO recommendation (id, task_id, google_event_id, google_calendar_id, status)
				VALUES (19, 11, 'existing-event-id', 'existing-calendar-id', 'SYNCED')
				""");
		}
	}

	private void 마이그레이션_적용(Connection connection) {
		ScriptUtils.executeSqlScript(connection,
			new ClassPathResource("db/migration/t09-add-recommendation-quality-columns.sql"));
	}

	private void SQL_실행(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private Connection 연결_설정(Path databasePath) throws SQLException {
		return DriverManager.getConnection(
			"jdbc:h2:file:" + databasePath.toAbsolutePath()
				+ ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_ON_EXIT=FALSE",
			"sa",
			""
		);
	}
}
