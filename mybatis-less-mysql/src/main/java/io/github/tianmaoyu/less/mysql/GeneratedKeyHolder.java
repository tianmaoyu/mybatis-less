package io.github.tianmaoyu.less.mysql;

/** Internal target for MyBatis useGeneratedKeys. Decouples keyProperty from the entity's key field name. */
public final class GeneratedKeyHolder {
    private Object value;
    public Object getValue() { return value; }
    public void setValue(Object value) { this.value = value; }
}
