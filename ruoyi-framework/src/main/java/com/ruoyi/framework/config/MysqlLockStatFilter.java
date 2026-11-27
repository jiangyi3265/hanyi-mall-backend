package com.ruoyi.framework.config;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.alibaba.druid.DbType;
import com.alibaba.druid.filter.stat.StatFilter;

/** Support the terminal MySQL scoped locking clauses used by the auction queries in Druid 1.2.27 statistics. */
class MysqlLockStatFilter extends StatFilter
{
    private static final Pattern SCOPED_LOCK = Pattern.compile(
            " FOR UPDATE OF [a-zA-Z0-9_]+(?:, *[a-zA-Z0-9_]+)*(?: SKIP LOCKED| NOWAIT)?\\z");

    @Override
    public String mergeSql(String sql, DbType dbType)
    {
        if (isMergeSql() && dbType == DbType.mysql && sql != null && sql.contains(" FOR UPDATE OF ")
                && !sql.contains("--") && !sql.contains("#") && !sql.contains("/*"))
        {
            Matcher lock = SCOPED_LOCK.matcher(sql);
            if (lock.find())
            {
                // Only the statistics key is parameterized. Keep separate keys for different lock targets and modes.
                return super.mergeSql(sql.substring(0, lock.start()), dbType) + lock.group();
            }
        }
        return super.mergeSql(sql, dbType);
    }
}
