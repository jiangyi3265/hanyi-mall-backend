package com.ruoyi.framework.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Arrays;
import com.alibaba.druid.DbType;
import com.alibaba.druid.filter.stat.StatFilter;
import com.alibaba.druid.mock.MockPreparedStatement;
import com.alibaba.druid.pool.DruidDataSource;
import com.alibaba.druid.spring.boot.autoconfigure.DruidDataSourceAutoConfigure;
import com.ruoyi.framework.config.properties.DruidProperties;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;

public class MysqlLockStatChecks
{
    @Import({DruidConfig.class, DruidProperties.class})
    @ImportAutoConfiguration(DruidDataSourceAutoConfigure.class)
    static class PoolConfiguration {}

    private static void check(boolean condition, String message)
    {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception
    {
        // Use the packaged profile and real Druid filter chain. Only the underlying JDBC driver is a fixture.
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(PoolConfiguration.class)
                .web(WebApplicationType.NONE).run(
                        "--spring.config.name=application-druid",
                        "--spring.datasource.druid.master.url=jdbc:mock:lockstats",
                        "--spring.datasource.druid.master.driver-class-name=com.alibaba.druid.mock.MockDriver",
                        "--spring.datasource.druid.master.db-type=mysql",
                        "--spring.datasource.druid.master.password=fixture",
                        "--spring.datasource.druid.initialSize=0", "--spring.datasource.druid.minIdle=0"))
        {
            DruidDataSource pool = context.getBean("masterDataSource", DruidDataSource.class);
            StatFilter filter = StatFilter.getStatFilter(pool);
            check(filter instanceof MysqlLockStatFilter && pool.getProxyFilters().stream().filter(StatFilter.class::isInstance).count() == 1,
                    "single configured SQL statistics filter");
            check(filter.isMergeSql() && filter.isLogSlowSql() && filter.getSlowSqlMillis() == 1000, "production statistics settings");
            StatFilter standard = new StatFilter();
            standard.setMergeSql(true);
            String query = "SELECT e.id FROM queue e JOIN binding b ON b.id=e.id WHERE e.status='pending' AND b.id=?";
            String merged = standard.mergeSql(query, DbType.mysql);
            check(!merged.equals(query), "fixture must be parameterized");
            try (Connection connection = pool.getConnection())
            {
                for (String lock : Arrays.asList("", " FOR UPDATE OF e SKIP LOCKED", " FOR UPDATE OF e,b",
                        " FOR UPDATE OF e", " FOR UPDATE OF a"))
                {
                    String sql = query + lock;
                    try (PreparedStatement statement = connection.prepareStatement(sql))
                    {
                        check(statement.unwrap(MockPreparedStatement.class).getSql().equals(sql), "SQL reaching JDBC changed");
                        check(pool.getDataSourceStat().getSqlStat(merged + lock) != null, "missing normalized statistics key: " + lock);
                    }
                }
            }
            for (String sql : Arrays.asList("SELECT 'FOR UPDATE OF e'", "SELECT 42 -- FOR UPDATE OF e", query + " FOR UPDATE"))
            {
                check(filter.mergeSql(sql, DbType.mysql).equals(standard.mergeSql(sql, DbType.mysql)), "ordinary SQL statistics changed");
            }
            filter.setMergeSql(false);
            check((query + " FOR UPDATE OF e").equals(filter.mergeSql(query + " FOR UPDATE OF e", DbType.mysql)), "merge disabled");
            System.out.println("PASS Druid profile, JDBC lock scope, scoped and ordinary SQL statistics");
        }
    }
}
