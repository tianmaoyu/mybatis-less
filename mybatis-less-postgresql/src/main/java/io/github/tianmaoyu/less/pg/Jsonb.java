package io.github.tianmaoyu.less.pg;

import java.lang.annotation.*;

/** Marks a dedicated Java object stored in a PostgreSQL jsonb column. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Jsonb {}
