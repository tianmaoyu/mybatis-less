package io.github.tianmaoyu.less;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Column {
    String value() default "";
    boolean defaultIfNull() default false;
    boolean readOnly() default false;
}
