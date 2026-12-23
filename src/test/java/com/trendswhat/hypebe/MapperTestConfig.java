package com.trendswhat.hypebe;

import javax.sql.DataSource;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import static org.mockito.Mockito.mock;

@TestConfiguration
@MapperScan(basePackageClasses = HypeBeApplication.class, annotationClass = Mapper.class)
public class MapperTestConfig {
	@Bean
	SqlSessionFactory sqlSessionFactory() throws Exception {
		var factory = new SqlSessionFactoryBean();
		factory.setDataSource(mock(DataSource.class));
		return factory.getObject();
	}
}
