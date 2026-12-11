package me.timetablescheduler.domain.calendar.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.zaxxer.hikari.HikariDataSource;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import me.timetablescheduler.TimetableSchedulerApplication;
import me.timetablescheduler.domain.calendar.CalendarToken;
import me.timetablescheduler.domain.calendar.CalendarTokenRepository;
import me.timetablescheduler.domain.preference.Preference;
import me.timetablescheduler.domain.preference.PreferenceRepository;
import me.timetablescheduler.domain.recommendation.Recommendation;
import me.timetablescheduler.domain.recommendation.RecommendationRepository;
import me.timetablescheduler.domain.recommendation.type.RecommendationMatchType;
import me.timetablescheduler.domain.recommendation.type.RecommendationStatus;
import me.timetablescheduler.domain.recommendation.service.RecommendationService;
import me.timetablescheduler.domain.task.Task;
import me.timetablescheduler.domain.task.type.TaskCategory;
import me.timetablescheduler.domain.task.type.TaskPriority;
import me.timetablescheduler.domain.task.TaskRepository;
import me.timetablescheduler.domain.task.service.TaskCancellationService;
import me.timetablescheduler.domain.task.type.TaskStatus;
import me.timetablescheduler.global.exception.CalendarException;
import me.timetablescheduler.global.exception.ExceptionCode;
import me.timetablescheduler.global.exception.RecommendationException;
import me.timetablescheduler.domain.user.User;
import me.timetablescheduler.domain.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
	classes = {TimetableSchedulerApplication.class, GoogleCalendarSyncIntegrationTest.CalendarStubConfiguration.class},
	properties = {"spring.sql.init.mode=always", "spring.jpa.hibernate.ddl-auto=validate"}
)
class GoogleCalendarSyncIntegrationTest {

	private static final LocalDate DATE = LocalDate.of(2026, 10, 22);
	private static final LocalDateTime START = DATE.atTime(10, 0);
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	@TempDir static Path databaseDirectory;

	@DynamicPropertySource
	static void 테스트_DB_설정(DynamicPropertyRegistry properties) {
		properties.add("spring.datasource.url", () -> "jdbc:h2:file:" + databaseDirectory.resolve("calendar-sync")
			+ ";MODE=MySQL;DATABASE_TO_UPPER=false;LOCK_TIMEOUT=5000;DB_CLOSE_ON_EXIT=FALSE");
	}

	@Autowired private RecommendationService service;
	@Autowired private TaskCancellationService cancellation;
	@Autowired private RecommendationRepository recommendations;
	@Autowired private TaskRepository tasks;
	@Autowired private UserRepository users;
	@Autowired private PreferenceRepository preferences;
	@Autowired private CalendarTokenRepository tokens;
	@Autowired private EventStore eventStore;
	@Autowired private HikariDataSource dataSource;
	@Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
	@MockitoBean private Clock clock;

	private User user;
	private Task task;

	@BeforeEach
	void 테스트_준비() {
		eventStore.초기화();
		when(clock.getZone()).thenReturn(SEOUL);
		when(clock.instant()).thenReturn(DATE.atTime(9, 0).atZone(SEOUL).toInstant());
		user = users.save(new User("테스터", UUID.randomUUID().toString().substring(0, 8) + "@example.com", "test-only-hash"));
		task = tasks.save(Task.create(user, "동기화 과제", TaskCategory.ASSIGNMENT, 60, DATE, null, null,
			null, null, null, TaskPriority.NORMAL, "설명"));
		preferences.save(Preference.createDefault(user));
		tokens.save(CalendarToken.create(user, "test-only-access", "test-only-refresh", DATE.plusDays(1).atStartOfDay()));
	}

	@Test
	void 초기화_DB_연결이_교체돼도_기존_추천을_확정하고_Google_이벤트를_한_번만_등록한다() throws Exception {
		jdbc.update("UPDATE task SET preferred_time_range = 'MORNING', preferred_day_of_week = 'THURSDAY' WHERE id = ?", task.getId());
		var candidate = recommendations.save(Recommendation.create(user, task, START, START.plusHours(1),
			1, 80, "기존 후보", RecommendationMatchType.GENERAL));
		var alternative = recommendations.save(Recommendation.create(user, task, START.plusHours(1), START.plusHours(2),
			2, 75, "다른 대안", RecommendationMatchType.GENERAL));

		// 파일 DB는 열어 둔 채 초기화 때 사용한 풀 연결만 모두 교체한다.
		try (var keepDatabaseOpen = java.sql.DriverManager.getConnection(dataSource.getJdbcUrl(),
			dataSource.getUsername(), dataSource.getPassword())) {
			dataSource.getHikariPoolMXBean().softEvictConnections();
			assertThat(service.select(user.getId(), candidate.getId()).status()).isEqualTo(RecommendationStatus.SYNCED);
			assertThat(service.select(user.getId(), candidate.getId()).status()).isEqualTo(RecommendationStatus.SYNCED);
		}

		var stored = recommendations.findById(candidate.getId()).orElseThrow();
		assertThat(stored.getMatchType()).isEqualTo(RecommendationMatchType.GENERAL);
		assertThat(stored.getGoogleEventId()).isNotBlank();
		assertThat(recommendations.findById(alternative.getId()).orElseThrow().getStatus()).isEqualTo(RecommendationStatus.REJECTED);
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.SCHEDULED);
		assertThat(eventStore.등록_횟수()).isEqualTo(1);
	}

	@Test
	void 생성_응답이_유실되면_고정된_Google_이벤트_ID를_조회해_복구한다() {
		Recommendation candidate = 후보_생성();
		eventStore.다음_등록_응답_유실_설정();

		service.select(user.getId(), candidate.getId());

		Recommendation stored = recommendations.findById(candidate.getId()).orElseThrow();
		assertThat(stored.getStatus()).isEqualTo(RecommendationStatus.SYNCED);
		assertThat(stored.getGoogleEventId()).isNotBlank();
		assertThat(eventStore.등록_횟수()).isEqualTo(1);
		assertThat(eventStore.이벤트_존재_여부(stored.getGoogleEventId())).isTrue();
	}

	@Test
	void 동기화_실패를_재시도하면_새로_생성하지_않고_기존_이벤트를_찾는다() {
		Recommendation candidate = 후보_생성();
		eventStore.다음_등록_응답_유실_설정();
		eventStore.지정_조회_실패_설정(2);

		service.select(user.getId(), candidate.getId());

		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus())
			.isEqualTo(RecommendationStatus.SYNC_FAILED);
		assertThat(eventStore.등록_횟수()).isEqualTo(1);

		service.select(user.getId(), candidate.getId());

		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus())
			.isEqualTo(RecommendationStatus.SYNCED);
		assertThat(eventStore.등록_횟수()).isEqualTo(1);
	}

	@Test
	void Google_등록_후_DB_커밋에_실패해도_중복_이벤트_없이_재시도한다() {
		Recommendation candidate = 후보_생성();
		String constraint = "t08_sync_" + candidate.getId();
		// 격리 H2에서 실제 UPDATE를 거부한다. 예약 SELECTED 저장은 허용한다.
		jdbc.execute("ALTER TABLE recommendation ADD CONSTRAINT " + constraint
			+ " CHECK (id <> " + candidate.getId() + " OR status <> 'SYNCED')");
		try {
			assertThatThrownBy(() -> service.select(user.getId(), candidate.getId()))
				.isInstanceOf(DataIntegrityViolationException.class);
		} finally {
			jdbc.execute("ALTER TABLE recommendation DROP CONSTRAINT " + constraint);
		}
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus())
			.isEqualTo(RecommendationStatus.SELECTED);
		String reservedId = recommendations.findById(candidate.getId()).orElseThrow().getGoogleEventId();
		assertThat(eventStore.이벤트_존재_여부(reservedId)).isTrue();
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus())
			.isEqualTo(me.timetablescheduler.domain.task.type.TaskStatus.SCHEDULED);
		assertThat(eventStore.등록_횟수()).isEqualTo(1);
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getGoogleEventId()).isEqualTo(reservedId);

		service.select(user.getId(), candidate.getId());

		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus())
			.isEqualTo(RecommendationStatus.SYNCED);
		assertThat(eventStore.등록_횟수()).isEqualTo(1);
	}

	@Test
	void 동시_선택과_응답_유실이_발생해도_Google_이벤트는_하나만_생성한다() throws Exception {
		Recommendation candidate = 후보_생성();
		eventStore.다음_등록_응답_유실_설정();
		CountDownLatch start = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(2)) {
			var first = executor.submit(() -> 완료_대기_후_선택(start, candidate.getId()));
			var second = executor.submit(() -> 완료_대기_후_선택(start, candidate.getId()));
			start.countDown();
			assertThat(first.get(10, TimeUnit.SECONDS)).isNull();
			assertThat(second.get(10, TimeUnit.SECONDS)).isNull();
		}

		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus())
			.isEqualTo(RecommendationStatus.SYNCED);
		assertThat(eventStore.등록_횟수()).isEqualTo(1);
	}

	private Throwable 완료_대기_후_선택(CountDownLatch start, Long recommendationId) {
		try {
			start.await();
			service.select(user.getId(), recommendationId);
			return null;
		} catch (Throwable error) {
			return error;
		}
	}

	@Test
	void 등록_충돌은_기존_이벤트를_검증한_경우에만_복구한다() {
		var candidate = 후보_생성();
		eventStore.conflictNextInsert.set(true);
		assertThat(service.select(user.getId(), candidate.getId()).status()).isEqualTo(RecommendationStatus.SYNCED);
		assertThat(eventStore.등록_횟수()).isEqualTo(1);
		assertThat(eventStore.events).hasSize(1);
		assertThat(eventStore.lookups.get()).isEqualTo(2);
	}

	@Test
	void 조회_결과가_불확실하면_이벤트를_등록하지_않는다() {
		var candidate = 후보_생성();
		eventStore.지정_조회_실패_설정(1);
		assertThat(service.select(user.getId(), candidate.getId()).status()).isEqualTo(RecommendationStatus.SYNC_FAILED);
		assertThat(eventStore.events).isEmpty();
		assertThat(eventStore.등록_횟수()).isZero();
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getGoogleEventId()).isNotBlank();
	}

	@Test
	void 삭제_응답을_잃어도_재등록은_차단하고_취소를_복구한다() {
		var candidate = 동기화된_후보();
		eventStore.loseNextDelete.set(true);

		assertThatThrownBy(() -> cancellation.cancel(task.getId(), user.getId()))
			.isInstanceOfSatisfying(CalendarException.class, error ->
				assertThat(error.getExceptionCode()).isEqualTo(ExceptionCode.GOOGLE_CALENDAR_CANCELLATION_UNCONFIRMED));
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus()).isEqualTo(RecommendationStatus.CANCEL_PENDING);
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.SCHEDULED);
		assertThatThrownBy(() -> service.select(user.getId(), candidate.getId())).isInstanceOf(RecommendationException.class);

		cancellation.cancel(task.getId(), user.getId());
		cancellation.cancel(task.getId(), user.getId());
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus()).isEqualTo(RecommendationStatus.CANCELED);
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.CANCELED);
		assertThat(eventStore.deletes.get()).isEqualTo(1);
		assertThat(eventStore.inserts.get()).isEqualTo(1);
	}

	@Test
	void 다른_캘린더에_연결되어_있으면_삭제하지_않는다() {
		var candidate = 동기화된_후보();
		eventStore.calendarId = "other-calendar";
		assertThatThrownBy(() -> cancellation.cancel(task.getId(), user.getId()))
			.isInstanceOfSatisfying(CalendarException.class, error ->
				assertThat(error.getExceptionCode()).isEqualTo(ExceptionCode.GOOGLE_CALENDAR_CANCELLATION_ACCOUNT_MISMATCH));
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.SCHEDULED);
		assertThat(eventStore.deletes.get()).isZero();
		assertThat(eventStore.events).containsKey(candidate.getGoogleEventId());
		eventStore.calendarId = "original-calendar";
		cancellation.cancel(task.getId(), user.getId());
		assertThat(eventStore.deletes.get()).isEqualTo(1);
	}

	@Test
	void 취소한_시간은_다른_충돌이_없으면_새_할_일에_추천할_수_있다() {
		동기화된_후보();
		var next = tasks.save(Task.create(user, "다른 작업", TaskCategory.PERSONAL, 60, DATE, null,
			null, null, null, null, TaskPriority.NORMAL, null, true, true, START.toLocalTime()));
		assertThat(service.recommend(user.getId(), next.getId()).recommendations()).isEmpty();
		cancellation.cancel(task.getId(), user.getId());
		assertThat(service.recommend(user.getId(), next.getId()).recommendations())
			.singleElement().satisfies(item -> assertThat(item.recommendedStartAt()).isEqualTo(START));
	}

	@Test
	void 같은_마이그레이션을_다시_실행해도_취소_이력과_캘린더_식별자는_보존된다() {
		var candidate = 동기화된_후보();
		cancellation.cancel(task.getId(), user.getId());
		var migration = new ResourceDatabasePopulator(new ClassPathResource("db/migration/add-recommendation-cancellation.sql"));
		migration.execute(jdbc.getDataSource());
		migration.execute(jdbc.getDataSource());
		var stored = recommendations.findById(candidate.getId()).orElseThrow();
		assertThat(stored.getStatus()).isEqualTo(RecommendationStatus.CANCELED);
		assertThat(stored.getGoogleCalendarId()).isEqualTo("original-calendar");
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.CANCELED);
	}

	@Test
	void 조회_뒤_Google_일정이_바뀌면_조건부_삭제가_실패하고_시간을_유지한다() {
		var candidate = 동기화된_후보();
		eventStore.changeBeforeDelete.set(true);
		assertThatThrownBy(() -> cancellation.cancel(task.getId(), user.getId())).isInstanceOf(CalendarException.class);
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.SCHEDULED);
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus()).isEqualTo(RecommendationStatus.CANCEL_PENDING);
		assertThat(eventStore.events).containsKey(candidate.getGoogleEventId());
	}

	@Test
	void 과거_기록의_원래_캘린더를_확인하지_못하면_확정_시간을_유지한다() {
		var candidate = 동기화된_후보();
		jdbc.update("UPDATE recommendation SET google_calendar_id = NULL WHERE id = ?", candidate.getId());
		String previous = eventStore.events.remove(candidate.getGoogleEventId());
		assertThatThrownBy(() -> cancellation.cancel(task.getId(), user.getId())).isInstanceOf(CalendarException.class);
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus()).isEqualTo(RecommendationStatus.SYNCED);
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.SCHEDULED);
		assertThat(eventStore.deletes.get()).isZero();
		eventStore.events.put(candidate.getGoogleEventId(), previous);
		cancellation.cancel(task.getId(), user.getId());
		assertThat(eventStore.deletes.get()).isEqualTo(1);
	}

	@Test
	void 삭제_후_DB_반영이_실패해도_재요청으로_복구한다() {
		var candidate = 동기화된_후보();
		jdbc.execute("ALTER TABLE recommendation ADD CONSTRAINT test_cancel_commit CHECK (id <> "
			+ candidate.getId() + " OR status <> 'CANCELED')");
		try {
			assertThatThrownBy(() -> cancellation.cancel(task.getId(), user.getId())).isInstanceOf(DataIntegrityViolationException.class);
		} finally {
			jdbc.execute("ALTER TABLE recommendation DROP CONSTRAINT test_cancel_commit");
		}
		assertThat(eventStore.events).doesNotContainKey(candidate.getGoogleEventId());
		assertThat(recommendations.findById(candidate.getId()).orElseThrow().getStatus()).isEqualTo(RecommendationStatus.CANCEL_PENDING);
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.SCHEDULED);
		cancellation.cancel(task.getId(), user.getId());
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.CANCELED);
		assertThat(eventStore.deletes.get()).isEqualTo(1);
	}

	@Test
	void 동시_취소_두_건과_등록_복구가_들어와도_이벤트는_한_번만_삭제한다() throws Exception {
		var candidate = 동기화된_후보();
		var deleting = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		eventStore.deleting = deleting;
		eventStore.releaseDelete = release;
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = executor.submit(() -> cancellation.cancel(task.getId(), user.getId()));
			try {
				assertThat(deleting.await(5, TimeUnit.SECONDS)).isTrue();
				var second = executor.submit(() -> cancellation.cancel(task.getId(), user.getId()));
				var recovery = executor.submit(() -> assertThatThrownBy(() -> service.select(user.getId(), candidate.getId()))
					.isInstanceOf(RecommendationException.class));
				release.countDown();
				first.get(5, TimeUnit.SECONDS);
				second.get(5, TimeUnit.SECONDS);
				recovery.get(5, TimeUnit.SECONDS);
			} finally {
				release.countDown();
			}
		}
		assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo(TaskStatus.CANCELED);
		assertThat(eventStore.deletes.get()).isEqualTo(1);
		assertThat(eventStore.inserts.get()).isEqualTo(1);
	}

	private Recommendation 동기화된_후보() {
		var candidate = 후보_생성();
		assertThat(service.select(user.getId(), candidate.getId()).status()).isEqualTo(RecommendationStatus.SYNCED);
		var stored = recommendations.findById(candidate.getId()).orElseThrow();
		assertThat(stored.getGoogleCalendarId()).isEqualTo("original-calendar");
		return stored;
	}

	private Recommendation 후보_생성() {
		return recommendations.save(Recommendation.create(user, task, START, START.plusHours(1), 1, 80, "기존 후보"));
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class CalendarStubConfiguration {
		@Bean
		EventStore eventStore() {
			return new EventStore();
		}

		@Bean
		@Primary
		GoogleCalendarClient googleCalendarClient(EventStore eventStore) {
			GoogleCalendarProperties properties = new GoogleCalendarProperties("test-client", "test-only-secret",
				"http://localhost/callback", "calendar-scope", "test-app", "Asia/Seoul");
			return new GoogleCalendarClient(properties, eventStore.transport());
		}
	}

	static class EventStore {
		private static final Pattern ID_FIELD = Pattern.compile("\\\"id\\\"\\s*:\\s*\\\"([0-9a-v]+)\\\"");
		private final Map<String, String> events = new ConcurrentHashMap<>();
		private final AtomicInteger inserts = new AtomicInteger();
		private final AtomicInteger lookups = new AtomicInteger();
		private final AtomicInteger deletes = new AtomicInteger();
		private final AtomicBoolean loseNextDelete = new AtomicBoolean();
		private final AtomicBoolean changeBeforeDelete = new AtomicBoolean();
		private volatile String calendarId = "original-calendar";
		private volatile CountDownLatch deleting;
		private volatile CountDownLatch releaseDelete;
		private final AtomicBoolean loseNextInsert = new AtomicBoolean();
		private final AtomicBoolean conflictNextInsert = new AtomicBoolean();
		private volatile int failedLookupCall = -1;

		HttpTransport transport() {
			return new HttpTransport() {
				@Override
				protected LowLevelHttpRequest buildRequest(String method, String url) {
					return new StubRequest(method, url, EventStore.this);
				}
			};
		}

		void 초기화() {
			events.clear();
			inserts.set(0);
			lookups.set(0);
			deletes.set(0);
			loseNextDelete.set(false);
			changeBeforeDelete.set(false);
			calendarId = "original-calendar";
			deleting = null;
			releaseDelete = null;
			loseNextInsert.set(false);
			conflictNextInsert.set(false);
			failedLookupCall = -1;
		}

		void 다음_등록_응답_유실_설정() {
			loseNextInsert.set(true);
		}

		void 지정_조회_실패_설정(int call) {
			failedLookupCall = call;
		}

		int 등록_횟수() {
			return inserts.get();
		}

		boolean 이벤트_존재_여부(String eventId) {
			return events.containsKey(eventId);
		}
	}

	static class StubRequest extends com.google.api.client.testing.http.MockLowLevelHttpRequest {
		private final String method;
		private final String url;
		private final EventStore eventStore;

		StubRequest(String method, String url, EventStore eventStore) {
			this.method = method;
			this.url = url;
			this.eventStore = eventStore;
		}

		@Override
		public LowLevelHttpResponse execute() throws IOException {
			if ("GET".equals(method) && url.endsWith("/calendars/primary")) {
				return 응답_생성(200, "{\"id\":\"" + eventStore.calendarId + "\"}");
			}
			if ("DELETE".equals(method) && url.contains("/calendars/original-calendar/events/")) {
				assertThat(getFirstHeaderValue("If-Match")).isEqualTo("\"event-revision\"");
				eventStore.deletes.incrementAndGet();
				if (eventStore.changeBeforeDelete.getAndSet(false)) {
					return 응답_생성(412, "{\"error\":{\"message\":\"changed event revision\"}}");
				}
				if (eventStore.deleting != null) {
					eventStore.deleting.countDown();
					try {
						if (!eventStore.releaseDelete.await(5, TimeUnit.SECONDS)) throw new IOException("delete test timed out");
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new IOException(e);
					}
				}
				eventStore.events.remove(url.substring(url.lastIndexOf('/') + 1));
				if (eventStore.loseNextDelete.getAndSet(false)) throw new java.net.SocketTimeoutException("lost delete response");
				return 응답_생성(204, "");
			}
			if (url.contains("/freeBusy")) {
				return 응답_생성(200, "{\"calendars\":{\"primary\":{\"busy\":[]}}}");
			}
			if ("POST".equals(method) && url.endsWith("/events")) {
				String body = 요청_본문();
				String eventId = 이벤트_ID_추출(body);
				eventStore.inserts.incrementAndGet();
				if (eventStore.events.putIfAbsent(eventId, body) != null
					|| eventStore.conflictNextInsert.getAndSet(false)) {
					return 응답_생성(409, "{\"error\":{\"message\":\"duplicate\"}}");
				}
				if (eventStore.loseNextInsert.compareAndSet(true, false)) {
					throw new java.net.SocketTimeoutException("test-only lost create response");
				}
				return 응답_생성(200, body);
			}
			if ("GET".equals(method) && url.contains("/events/")) {
				int call = eventStore.lookups.incrementAndGet();
				if (call == eventStore.failedLookupCall) {
					throw new java.net.SocketTimeoutException("test-only lookup failure");
				}
				String eventId = url.substring(url.lastIndexOf('/') + 1);
				String body = eventStore.events.get(eventId);
				return body == null ? 응답_생성(404, "{\"error\":{\"message\":\"not found\"}}")
					: 응답_생성(200, "{\"etag\":\"\\\"event-revision\\\"\"," + body.substring(1));
			}
			return 응답_생성(500, "{\"error\":{\"message\":\"unexpected request\"}}");
		}

		private String 요청_본문() throws IOException {
			return getContentAsString();
		}

		private String 이벤트_ID_추출(String body) {
			Matcher matcher = EventStore.ID_FIELD.matcher(body);
			if (!matcher.find()) {
				throw new AssertionError("Google 이벤트 생성 요청에 ID가 없습니다.");
			}
			return matcher.group(1);
		}

		private LowLevelHttpResponse 응답_생성(int status, String body) {
			return new MockLowLevelHttpResponse().setStatusCode(status)
				.setContentType("application/json").setContent(body);
		}
	}
}
