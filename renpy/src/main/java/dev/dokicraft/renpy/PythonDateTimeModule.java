package dev.dokicraft.renpy;

import java.time.LocalDate;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.WeekFields;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Small, deterministic-surface compatibility module for Python's datetime API. */
public final class PythonDateTimeModule {
    private PythonDateTimeModule() {}

    public static void install(RenPyVariables variables) {
        DateType dateType = new DateType();
        DateTimeType dateTimeType = new DateTimeType();
        variables.registerValue("datetime", new DateTimeModule(dateTimeType, dateType));
        // Import statements are currently no-op nodes in the Python subset parser.
        // These aliases keep the common `from datetime import date/datetime` forms
        // functional without executing a host-language import.
        variables.registerValue("date", dateType);
    }

    private static void requireNoArguments(String method, List<Object> args, Map<String, Object> kwargs) {
        if (!args.isEmpty() || !kwargs.isEmpty())
            throw new RenPyException("TypeError: " + method + "() takes no arguments");
    }

    private static final class DateTimeModule implements PyObject {
        private final DateTimeType dateTimeType;
        private final DateType dateType;

        private DateTimeModule(DateTimeType dateTimeType, DateType dateType) {
            this.dateTimeType = dateTimeType;
            this.dateType = dateType;
        }

        @Override public Object getAttr(String name) {
            return switch (name) {
                case "datetime" -> dateTimeType;
                case "date" -> dateType;
                // Compatibility for `from datetime import datetime`, whose import
                // statement is intentionally inert in the restricted parser.
                case "now", "today" -> dateTimeType.getAttr(name);
                default -> throw new RenPyException("AttributeError: module 'datetime' has no attribute '" + name + "'");
            };
        }

        @Override public void setAttr(String name, Object value) {
            throw new RenPyException("AttributeError: module 'datetime' is read-only");
        }

        @Override public String toString() { return "<module 'datetime'>"; }
    }

    private static final class DateTimeType implements PyObject {
        @Override public Object getAttr(String name) {
            return switch (name) {
                case "now", "today" -> (PyCallable) (args, kwargs) -> {
                    if (args.size() > 1 || kwargs.size() > 1 || (!kwargs.isEmpty() && !kwargs.containsKey("tz")))
                        throw new RenPyException("TypeError: datetime." + name + "() accepts an optional tz argument");
                    if (!args.isEmpty() && kwargs.containsKey("tz"))
                        throw new RenPyException("TypeError: datetime." + name + "() got multiple values for tz");
                    Object tz = !args.isEmpty() ? args.get(0) : kwargs.get("tz");
                    ZoneId zone = tz == null ? ZoneId.systemDefault() : parseZone(tz);
                    return new DateTimeValue(ZonedDateTime.now(zone));
                };
                default -> throw new RenPyException("AttributeError: type 'datetime' has no attribute '" + name + "'");
            };
        }
        @Override public void setAttr(String name, Object value) {
            throw new RenPyException("AttributeError: type 'datetime' is read-only");
        }
        @Override public String toString() { return "<class 'datetime.datetime'>"; }
    }

    private static final class DateType implements PyObject {
        @Override public Object getAttr(String name) {
            if (name.equals("today")) return (PyCallable) (args, kwargs) -> {
                requireNoArguments("date.today", args, kwargs);
                return new DateValue(LocalDate.now());
            };
            throw new RenPyException("AttributeError: type 'date' has no attribute '" + name + "'");
        }
        @Override public void setAttr(String name, Object value) {
            throw new RenPyException("AttributeError: type 'date' is read-only");
        }
        @Override public String toString() { return "<class 'datetime.date'>"; }
    }

    private record DateTimeValue(ZonedDateTime value) implements PyObject, PyBinaryOperator {
        @Override public Object getAttr(String name) {
            return switch (name) {
                case "year" -> (long) value.getYear();
                case "month" -> (long) value.getMonthValue();
                case "day" -> (long) value.getDayOfMonth();
                case "hour" -> (long) value.getHour();
                case "minute" -> (long) value.getMinute();
                case "second" -> (long) value.getSecond();
                case "microsecond" -> (long) (value.getNano() / 1_000);
                case "weekday" -> (PyCallable) (a, k) -> { requireNoArguments("datetime.weekday", a, k); return (long) (value.getDayOfWeek().getValue() - 1); };
                case "isoweekday" -> (PyCallable) (a, k) -> { requireNoArguments("datetime.isoweekday", a, k); return (long) value.getDayOfWeek().getValue(); };
                case "date" -> (PyCallable) (a, k) -> { requireNoArguments("datetime.date", a, k); return new DateValue(value.toLocalDate()); };
                case "strftime" -> (PyCallable) (a, k) -> strftime(value, singleFormatArgument("datetime.strftime", a, k));
                case "isoformat" -> (PyCallable) (a, k) -> { requireNoArguments("datetime.isoformat", a, k); return value.toLocalDateTime().toString(); };
                default -> throw new RenPyException("AttributeError: datetime object has no attribute '" + name + "'");
            };
        }
        @Override public void setAttr(String name, Object value) {
            throw new RenPyException("AttributeError: datetime attributes are read-only");
        }
        @Override public Object applyBinary(String operator, Object right) {
            if (operator.equals("-") && right instanceof DateTimeValue other)
                return new TimeDeltaValue(Duration.between(other.value.toInstant(), value.toInstant()));
            if (operator.equals("-") && right instanceof DateValue)
                throw new RenPyException("TypeError: can't subtract datetime.datetime and datetime.date");
            throw new RenPyException("TypeError: unsupported operand types for " + operator + ": datetime.datetime and " + Py.repr(right));
        }
        @Override public String toString() { return value.toLocalDateTime().toString().replace('T', ' '); }
    }

    private record DateValue(LocalDate value) implements PyObject, PyBinaryOperator {
        @Override public Object getAttr(String name) {
            return switch (name) {
                case "year" -> (long) value.getYear();
                case "month" -> (long) value.getMonthValue();
                case "day" -> (long) value.getDayOfMonth();
                case "weekday" -> (PyCallable) (a, k) -> { requireNoArguments("date.weekday", a, k); return (long) (value.getDayOfWeek().getValue() - 1); };
                case "isoweekday" -> (PyCallable) (a, k) -> { requireNoArguments("date.isoweekday", a, k); return (long) value.getDayOfWeek().getValue(); };
                case "strftime" -> (PyCallable) (a, k) -> strftime(value.atStartOfDay(ZoneId.systemDefault()), singleFormatArgument("date.strftime", a, k));
                case "isoformat" -> (PyCallable) (a, k) -> { requireNoArguments("date.isoformat", a, k); return value.toString(); };
                default -> throw new RenPyException("AttributeError: date object has no attribute '" + name + "'");
            };
        }
        @Override public void setAttr(String name, Object value) {
            throw new RenPyException("AttributeError: date attributes are read-only");
        }
        @Override public Object applyBinary(String operator, Object right) {
            if (operator.equals("-") && right instanceof DateValue other)
                return new TimeDeltaValue(Duration.ofDays(ChronoUnit.DAYS.between(other.value, value)));
            if (operator.equals("-") && right instanceof DateTimeValue)
                throw new RenPyException("TypeError: can't subtract datetime.datetime from datetime.date");
            throw new RenPyException("TypeError: unsupported operand types for " + operator + ": datetime.date and " + Py.repr(right));
        }
        @Override public String toString() { return value.toString(); }
    }

    /** Python timedelta: normalized day/second/microsecond fields backed by java.time.Duration. */
    private record TimeDeltaValue(Duration value) implements PyObject {
        private static final long MICROS_PER_SECOND = 1_000_000L;
        private static final long MICROS_PER_DAY = 86_400L * MICROS_PER_SECOND;

        private long totalMicros() {
            return Math.addExact(Math.multiplyExact(value.getSeconds(), MICROS_PER_SECOND), value.getNano() / 1_000L);
        }
        @Override public Object getAttr(String name) {
            long micros = totalMicros();
            long days = Math.floorDiv(micros, MICROS_PER_DAY);
            long dayRemainder = Math.floorMod(micros, MICROS_PER_DAY);
            return switch (name) {
                case "days" -> days;
                case "seconds" -> dayRemainder / MICROS_PER_SECOND;
                case "microseconds" -> dayRemainder % MICROS_PER_SECOND;
                case "total_seconds" -> (PyCallable) (args, kwargs) -> {
                    requireNoArguments("timedelta.total_seconds", args, kwargs);
                    return micros / 1_000_000.0;
                };
                case "total_seconds_value" -> micros / 1_000_000.0;
                default -> throw new RenPyException("AttributeError: timedelta object has no attribute '" + name + "'");
            };
        }
        @Override public void setAttr(String name, Object value) {
            throw new RenPyException("AttributeError: timedelta attributes are read-only");
        }
        @Override public String toString() {
            long micros = totalMicros();
            long days = Math.floorDiv(micros, MICROS_PER_DAY);
            long remainder = Math.floorMod(micros, MICROS_PER_DAY);
            long seconds = remainder / MICROS_PER_SECOND;
            long fraction = remainder % MICROS_PER_SECOND;
            long hours = seconds / 3600;
            long minutes = (seconds % 3600) / 60;
            long secs = seconds % 60;
            String clock = String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs);
            if (fraction != 0) clock += String.format(Locale.ROOT, ".%06d", fraction);
            return days == 0 ? clock : days + (Math.abs(days) == 1 ? " day, " : " days, ") + clock;
        }
    }

    private static String singleFormatArgument(String method, List<Object> args, Map<String, Object> kwargs) {
        if (args.size() != 1 || !kwargs.isEmpty() || !(args.get(0) instanceof String format))
            throw new RenPyException("TypeError: " + method + "() requires one format string");
        return format;
    }

    private static ZoneId parseZone(Object raw) {
        if (raw instanceof String id) {
            try { return ZoneId.of(id); }
            catch (RuntimeException ignored) { throw new RenPyException("ValueError: unknown timezone '" + id + "'"); }
        }
        throw new RenPyException("TypeError: datetime.now(tz) expects a timezone name or None");
    }

    /** Python strftime directives used by DDLC and common scripts. */
    private static String strftime(ZonedDateTime value, String format) {
        StringBuilder out = new StringBuilder(format.length() + 16);
        for (int i = 0; i < format.length(); i++) {
            char ch = format.charAt(i);
            if (ch != '%' || i + 1 >= format.length()) { out.append(ch); continue; }
            char code = format.charAt(++i);
            switch (code) {
                case '%' -> out.append('%');
                case 'Y' -> out.append(pattern(value, "yyyy"));
                case 'y' -> out.append(pattern(value, "yy"));
                case 'm' -> out.append(pattern(value, "MM"));
                case 'd' -> out.append(pattern(value, "dd"));
                case 'e' -> out.append(String.format(Locale.ROOT, "%2d", value.getDayOfMonth()));
                case 'H' -> out.append(pattern(value, "HH"));
                case 'I' -> out.append(pattern(value, "hh"));
                case 'M' -> out.append(pattern(value, "mm"));
                case 'S' -> out.append(pattern(value, "ss"));
                case 'f' -> out.append(String.format(Locale.ROOT, "%06d", value.getNano() / 1_000));
                case 'p' -> out.append(pattern(value, "a"));
                case 'a' -> out.append(pattern(value, "EEE"));
                case 'A' -> out.append(pattern(value, "EEEE"));
                case 'b' -> out.append(pattern(value, "MMM"));
                case 'B' -> out.append(pattern(value, "MMMM"));
                case 'j' -> out.append(String.format(Locale.ROOT, "%03d", value.getDayOfYear()));
                case 'w' -> out.append(value.getDayOfWeek().getValue() % 7);
                case 'u' -> out.append(value.getDayOfWeek().getValue());
                case 'U' -> out.append(String.format(Locale.ROOT, "%02d", value.get(WeekFields.SUNDAY_START.weekOfYear())));
                case 'W' -> out.append(String.format(Locale.ROOT, "%02d", value.get(WeekFields.ISO.weekOfYear())));
                case 'z' -> out.append(pattern(value, "xx"));
                case 'Z' -> out.append(value.getZone().getDisplayName(TextStyle.SHORT, Locale.getDefault()));
                case 'c' -> out.append(pattern(value, "EEE MMM dd HH:mm:ss yyyy"));
                case 'x' -> out.append(pattern(value, "MM/dd/yy"));
                case 'X' -> out.append(pattern(value, "HH:mm:ss"));
                default -> { out.append('%').append(code); }
            }
        }
        return out.toString();
    }

    private static String pattern(ZonedDateTime value, String pattern) {
        return DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(value);
    }
}
