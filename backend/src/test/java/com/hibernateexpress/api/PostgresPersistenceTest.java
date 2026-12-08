package com.hibernateexpress.api;

import com.hibernateexpress.store.Database;
import com.hibernateexpress.store.PostgresDatabase;
import com.hibernateexpress.store.PostgresDatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The persistence tests on a real PostgreSQL (when HX_TEST_DATABASE_URL is set). */
@EnabledIfEnvironmentVariable(named = "HX_TEST_DATABASE_URL", matches = "jdbc:postgresql:.+")
class PostgresPersistenceTest extends PersistenceTests {

  @BeforeEach
  void clean() throws Exception {
    PostgresDatabaseTest.reset();
  }

  @Override
  Database open() {
    return new PostgresDatabase(System.getenv("HX_TEST_DATABASE_URL"), null, null);
  }
}
