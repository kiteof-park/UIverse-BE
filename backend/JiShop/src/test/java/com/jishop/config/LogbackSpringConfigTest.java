package com.jishop.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.status.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LogFile;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D14(로그 레벨 설정 미적용, 로그 파일 위치 미지정) 테스트
 * Spring Boot가 앱을 띄울 때와 같은 경로(LoggingSystem)로 logback-spring.xml을 읽혀,
 * 프로필별 로그 레벨, 로그 파일 위치, 설정 오류를 확인한다.
 *
 * 로그 설정은 JVM 전체에 걸리므로, 테스트 전 상태를 저장해 두었다가 끝나면 되돌린다(리뷰 R1-1).
 * 되돌리는 것은 LOG_FILE·LOG_PATH 시스템 속성과, 레벨을 직접 정해 둔 로거들의 레벨이다.
 * 출력(콘솔·파일)은 프로필 없는 기본 설정으로 다시 만든다. 다른 테스트도 같은 기본 설정으로 돈다.
 */
class LogbackSpringConfigTest {

    private static final String CONFIG_LOCATION = "classpath:logback-spring.xml";

    @TempDir
    Path logDir;

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    /** 이번 설정을 읽기 시작한 시각. 그 전에 쌓인 logback 상태 기록은 보지 않는다 */
    private long configuredAt;

    /** 이 테스트가 시작하기 전의 로그 상태 */
    private LoggingState stateBeforeTest;

    @BeforeEach
    void saveLoggingState() {
        stateBeforeTest = captureLoggingState();
    }

    @AfterEach
    void restoreLoggingState() {
        restore(stateBeforeTest);
    }

    @Test
    @DisplayName("테스트가 끝나면 테스트 전의 로그 폴더 속성과 로거 레벨을 되돌린다 - 리뷰 R1-1")
    void restoresLoggingStateFromBeforeTest() {
        // 실행 옵션이 로그 폴더와 로거 레벨을 미리 정해 둔 상황을 만든다
        String presetLogPath = logDir.resolve("preset").toString();
        System.setProperty("LOG_PATH", presetLogPath);
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.getLogger("com.jishop.popular").setLevel(Level.DEBUG);
        LoggingState before = captureLoggingState();

        // 로그 설정을 바꾼 뒤 되돌린다(이 테스트 클래스의 다른 테스트가 하는 일과 같다)
        initializeWithProfiles("prod");
        restore(before);

        assertThat(System.getProperty("LOG_PATH")).isEqualTo(presetLogPath);
        assertThat(System.getProperty("LOG_FILE")).isEqualTo(before.logFile());
        assertThat(context.getLogger("com.jishop.popular").getLevel()).isEqualTo(Level.DEBUG);
        assertThat(rootLogger(context).getLevel()).isEqualTo(Level.INFO);
    }

    @Test
    @DisplayName("운영(prod) 프로필에서는 경고 이상만 남긴다 - D14")
    void prodProfileLogsWarnAndAbove() {
        LoggerContext context = initializeWithProfiles("prod");

        assertThat(rootLogger(context).getLevel()).isEqualTo(Level.WARN);
    }

    @Test
    @DisplayName("운영이 아닌 프로필에서는 지금처럼 INFO 이상을 남긴다 - D14")
    void otherProfilesLogInfoAndAbove() {
        assertThat(rootLogger(initializeWithProfiles()).getLevel()).isEqualTo(Level.INFO);
        assertThat(rootLogger(initializeWithProfiles("local")).getLevel()).isEqualTo(Level.INFO);
    }

    @Test
    @DisplayName("운영에서도 SQL 로거는 설정 파일의 의도대로 INFO다 - D14")
    void sqlLoggersUseConfiguredLevel() {
        LoggerContext context = initializeWithProfiles("prod");

        assertThat(context.getLogger("org.hibernate.SQL").getLevel()).isEqualTo(Level.INFO);
        assertThat(context.getLogger("org.hibernate.type.descriptor.sql.BasicBinder").getLevel()).isEqualTo(Level.INFO);
    }

    @Test
    @DisplayName("로그 파일은 LOG_PATH 폴더의 jishop.log에 남는다 - D14")
    void logFileGoesToConfiguredPath() throws Exception {
        LoggerContext context = initializeWithProfiles();
        Appender<ILoggingEvent> file = rootLogger(context).getAppender("FILE");

        assertThat(file).isInstanceOf(RollingFileAppender.class);
        Path logFile = logDir.resolve("jishop.log");
        assertThat(Path.of(((RollingFileAppender<ILoggingEvent>) file).getFile())).isEqualTo(logFile);

        // 실제로 그 파일에 기록되는지 본다
        // 파일 인코딩은 실행 환경의 file.encoding을 따르므로, 영문 문구를 쓰고 어떤 인코딩이어도 깨지지 않게 읽는다
        LoggerFactory.getLogger(LogbackSpringConfigTest.class).warn("D14-log-file-location-check");
        assertThat(Files.readString(logFile, StandardCharsets.ISO_8859_1)).contains("D14-log-file-location-check");
    }

    @Test
    @DisplayName("설정을 읽을 때 오류가 없고, root에는 콘솔·파일 출력만 붙는다 - D14")
    void configurationHasNoErrorsAndKeepsConsoleAndFile() {
        LoggerContext context = initializeWithProfiles("prod");

        List<String> errors = context.getStatusManager().getCopyOfStatusList().stream()
                .filter(status -> status.getLevel() == Status.ERROR)
                .filter(status -> status.getTimestamp() >= configuredAt)
                .map(Status::getMessage)
                .toList();
        assertThat(errors).isEmpty();

        // 수정 전에도 통과한다. 없는 STASH 참조는 오류 기록 없이 무시되기 때문이다.
        // 이 테스트는 출력 구성이 바뀌지 않았는지 지키는 회귀 테스트다
        List<String> appenders = new ArrayList<>();
        rootLogger(context).iteratorForAppenders().forEachRemaining(appender -> appenders.add(appender.getName()));
        assertThat(appenders).containsExactlyInAnyOrder("CONSOLE", "FILE");
    }

    /** 앱이 뜰 때처럼 프로필과 로그 폴더(logging.file.path)를 주고 logback-spring.xml을 읽힌다 */
    private LoggerContext initializeWithProfiles(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        environment.setProperty("logging.file.path", logDir.toString());
        configuredAt = System.currentTimeMillis();
        return initialize(environment);
    }

    private LoggerContext initialize(MockEnvironment environment) {
        // 이미 설정된 로그 시스템은 다시 읽지 않으므로, 먼저 정리한다
        loggingSystem.cleanUp();
        loggingSystem.beforeInitialize();
        loggingSystem.initialize(new LoggingInitializationContext(environment), CONFIG_LOCATION, LogFile.get(environment));
        return (LoggerContext) LoggerFactory.getILoggerFactory();
    }

    private static Logger rootLogger(LoggerContext context) {
        return context.getLogger(Logger.ROOT_LOGGER_NAME);
    }

    /** 테스트 전 로그 상태: 시스템 속성 두 개와, 레벨을 직접 정해 둔 로거들의 레벨 */
    private record LoggingState(String logFile, String logPath, Map<String, Level> levels) {
    }

    private static LoggingState captureLoggingState() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Map<String, Level> levels = new HashMap<>();
        for (Logger logger : context.getLoggerList()) {
            if (logger.getLevel() != null) {
                levels.put(logger.getName(), logger.getLevel());
            }
        }
        return new LoggingState(System.getProperty("LOG_FILE"), System.getProperty("LOG_PATH"), levels);
    }

    private void restore(LoggingState state) {
        // 시스템 속성: 원래 값이 있었으면 그 값으로, 없었으면 지운다
        restoreSystemProperty("LOG_FILE", state.logFile());
        restoreSystemProperty("LOG_PATH", state.logPath());

        // 출력은 프로필 없는 기본 설정으로 다시 만든다. LOG_PATH를 되돌렸으므로 파일 위치도 테스트 전과 같다
        LoggerContext context = initialize(new MockEnvironment());

        // 레벨: 테스트 전에 정해 둔 로거는 그 레벨로, 그 밖의 로거는 정한 레벨을 지운다
        for (Logger logger : context.getLoggerList()) {
            Level before = state.levels().get(logger.getName());
            if (Logger.ROOT_LOGGER_NAME.equals(logger.getName())) {
                if (before != null) {
                    logger.setLevel(before);
                }
                continue;
            }
            logger.setLevel(before);
        }
    }

    private static void restoreSystemProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
