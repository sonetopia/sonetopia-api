package com.sonetopia;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// Uses src/test/resources/application.properties like every other test, so the database can be
// overridden with SPRING_DATASOURCE_* (properties set here would win over those variables).
@SpringBootTest
class SonetopiaApiApplicationTests {

	@Test
	void contextLoads() {
	}

}
