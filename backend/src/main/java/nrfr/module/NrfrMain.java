package nrfr.module;

import android.os.IBinder;
import android.os.PersistableBundle;
import android.os.Process;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Root-only command line backend loaded through app_process by the module WebUI. */
public final class NrfrMain {
    private static final File CONFIG_DIR = new File("/data/adb/nrfr");
    private static final File CONFIG_FILE = new File(CONFIG_DIR, "config.properties");

    private static final String KEY_COUNTRY = "sim_country_iso_override_string";
    private static final String KEY_NAME_ENABLED = "carrier_name_override_bool";
    private static final String KEY_NAME = "carrier_name_string";
    private static final String KEY_FORCE_HOME = "force_home_network_bool";

    private NrfrMain() {}

    public static void main(String[] args) {
        try {
            requireRoot();
            exemptHiddenApis();
            if (args.length == 0) {
                throw new IllegalArgumentException("缺少命令");
            }
            switch (args[0]) {
                case "status":
                    System.out.println(buildStatusJson());
                    return;
                case "slot-signature":
                    System.out.println(buildSlotSignature(readSimSnapshot()));
                    return;
                case "apply":
                    handleApply(args);
                    return;
                case "reset":
                    handleReset(args);
                    return;
                case "apply-saved":
                    System.out.println(applySaved());
                    return;
                default:
                    throw new IllegalArgumentException("未知命令: " + args[0]);
            }
        } catch (Throwable error) {
            Throwable cause = unwrap(error);
            System.err.println("{\"ok\":false,\"error\":\"" + jsonEscape(userMessage(cause)) + "\"}");
            System.exit(1);
        }
    }

    private static void handleApply(String[] args) throws Exception {
        if (args.length != 4) {
            throw new IllegalArgumentException("用法: apply <slot> <country|-> <carrier-base64url|->");
        }
        int slot = parseSlot(args[1]);
        String country = "-".equals(args[2]) ? "" : args[2].trim().toLowerCase(Locale.ROOT);
        String carrier = "-".equals(args[3]) ? "" : decodeBase64Url(args[3]).trim();
        if (!country.isEmpty() && !country.matches("[a-z]{2}")) {
            throw new IllegalArgumentException("国家码必须是两个英文字母");
        }
        if (carrier.length() > 64) {
            throw new IllegalArgumentException("运营商名称不能超过 64 个字符");
        }
        if (country.isEmpty() && carrier.isEmpty()) {
            handleReset(new String[] {"reset", String.valueOf(slot)});
            return;
        }

        Map<Integer, SimInfo> simsBySlot = readSimSnapshot();
        SimInfo sim = simsBySlot.get(slot);
        if (sim == null) {
            throw new IllegalStateException("SIM" + (slot + 1) + " 当前不可用");
        }
        PersistableBundle bundle = makeBundle(country, carrier);
        overrideConfig(sim.subId, bundle);
        waitUntilConfigMatches(sim.subId, country, carrier);
        saveSlotConfig(slot, country, carrier);
        System.out.println("{\"ok\":true,\"message\":\"SIM" + (slot + 1) + " 配置已生效\"}");
    }

    private static void handleReset(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("用法: reset <slot>");
        }
        int slot = parseSlot(args[1]);
        SimInfo sim = readSimSnapshot().get(slot);
        if (sim == null) {
            clearSlotConfig(slot);
            System.out.println("{\"ok\":true,\"message\":\"已清除 SIM" + (slot + 1)
                    + " 的自动应用配置；当前卡槽无活动 SIM\"}");
            return;
        }
        overrideConfig(sim.subId, null);
        clearSlotConfig(slot);
        System.out.println("{\"ok\":true,\"message\":\"SIM" + (slot + 1) + " 已还原\"}");
    }

    private static String applySaved() throws Exception {
        Properties saved = loadProperties();
        Map<Integer, SimInfo> simsBySlot = readSimSnapshot();
        List<String> applied = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (int slot = 0; slot < 4; slot++) {
            if (!"true".equals(saved.getProperty(slotKey(slot, "enabled")))) {
                continue;
            }
            SimInfo sim = simsBySlot.get(slot);
            if (sim == null) {
                errors.add("SIM" + (slot + 1) + " 不可用");
                continue;
            }
            String country = saved.getProperty(slotKey(slot, "country"), "");
            String carrier = saved.getProperty(slotKey(slot, "carrier"), "");
            try {
                overrideConfig(sim.subId, makeBundle(country, carrier));
                waitUntilConfigMatches(sim.subId, country, carrier);
                applied.add("SIM" + (slot + 1));
            } catch (Throwable error) {
                errors.add("SIM" + (slot + 1) + ": " + userMessage(unwrap(error)));
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException(String.join("；", errors));
        }
        return "{\"ok\":true,\"applied\":" + jsonArray(applied) + "}";
    }

    private static String buildStatusJson() throws Exception {
        Map<Integer, SimInfo> simsBySlot = readSimSnapshot();
        Properties saved = loadProperties();
        List<SimInfo> sims = new ArrayList<>(simsBySlot.values());
        Collections.sort(sims, Comparator.comparingInt(value -> value.slot));

        StringBuilder json = new StringBuilder();
        json.append("{\"ok\":true,\"sdk\":").append(android.os.Build.VERSION.SDK_INT)
                .append(",\"sims\":[");
        for (int index = 0; index < sims.size(); index++) {
            if (index > 0) json.append(',');
            SimInfo sim = sims.get(index);
            PersistableBundle config = getConfigForSubId(sim.subId);
            String country = config.getString(KEY_COUNTRY);
            if (country == null) country = "";
            String overrideCarrier = config.getBoolean(KEY_NAME_ENABLED, false)
                    ? config.getString(KEY_NAME) : "";
            if (overrideCarrier == null) overrideCarrier = "";
            String savedCountry = saved.getProperty(slotKey(sim.slot, "country"), "");
            String savedCarrier = saved.getProperty(slotKey(sim.slot, "carrier"), "");
            boolean savedEnabled = "true".equals(saved.getProperty(slotKey(sim.slot, "enabled")));
            json.append('{')
                    .append("\"slot\":").append(sim.slot).append(',')
                    .append("\"subId\":").append(sim.subId).append(',')
                    .append("\"carrierName\":\"").append(jsonEscape(sim.carrierName)).append("\",")
                    .append("\"country\":\"").append(jsonEscape(country)).append("\",")
                    .append("\"overrideCarrier\":\"").append(jsonEscape(overrideCarrier)).append("\",")
                    .append("\"savedCountry\":\"").append(jsonEscape(savedCountry)).append("\",")
                    .append("\"savedCarrier\":\"").append(jsonEscape(savedCarrier)).append("\",")
                    .append("\"overridden\":").append(savedEnabled)
                    .append('}');
        }
        json.append("]}");
        return json.toString();
    }

    private static PersistableBundle makeBundle(String country, String carrier) {
        PersistableBundle bundle = new PersistableBundle();
        if (!country.isEmpty()) {
            bundle.putString(KEY_COUNTRY, country.toLowerCase(Locale.ROOT));
        }
        if (!carrier.isEmpty()) {
            bundle.putBoolean(KEY_NAME_ENABLED, true);
            bundle.putString(KEY_NAME, carrier);
            bundle.putBoolean(KEY_FORCE_HOME, true);
        }
        return bundle;
    }

    private static void overrideConfig(int subId, PersistableBundle bundle) throws Exception {
        Object loader = getCarrierConfigLoader();
        try {
            Method persistentOverride = loader.getClass().getMethod(
                    "overrideConfig", int.class, PersistableBundle.class, boolean.class);
            invokeWithTimeout(persistentOverride, loader, subId, bundle, true);
            return;
        } catch (NoSuchMethodException ignored) {
            // Some vendor Android 11-13 builds retain the older non-persistent signature.
        }

        Method legacyOverride = loader.getClass().getMethod(
                "overrideConfig", int.class, PersistableBundle.class);
        invokeWithTimeout(legacyOverride, loader, subId, bundle);
    }

    private static Object getCarrierConfigLoader() throws Exception {
        return getBinderInterface(
                "carrier_config",
                "com.android.internal.telephony.ICarrierConfigLoader$Stub",
                "运营商配置服务");
    }

    private static PersistableBundle getConfigForSubId(int subId) throws Exception {
        Object result = invokeServiceQuery(getCarrierConfigLoader(), "getConfigForSubId", subId);
        return result instanceof PersistableBundle ? (PersistableBundle) result : new PersistableBundle();
    }

    private static void exemptHiddenApis() {
        try {
            Class<?> vmRuntime = Class.forName("dalvik.system.VMRuntime");
            Method getRuntime = vmRuntime.getDeclaredMethod("getRuntime");
            Method setExemptions = vmRuntime.getDeclaredMethod("setHiddenApiExemptions", String[].class);
            Object runtime = getRuntime.invoke(null);
            setExemptions.invoke(runtime, (Object) new String[] {"L", "I"});
        } catch (Throwable ignored) {
            // app_process is normally trusted; continue and let the real Binder lookup report failures.
        }
    }

    private static void waitUntilConfigMatches(
            int subId, String country, String carrier) throws Exception {
        long deadline = System.currentTimeMillis() + 12_000L;
        while (System.currentTimeMillis() < deadline) {
            PersistableBundle config = getConfigForSubId(subId);
            String currentCountry = config.getString(KEY_COUNTRY);
            String currentCarrier = config.getString(KEY_NAME);
            boolean matches = (country.isEmpty() || country.equals(currentCountry))
                    && (carrier.isEmpty() || (config.getBoolean(KEY_NAME_ENABLED, false)
                    && carrier.equals(currentCarrier)));
            if (matches) return;
            Thread.sleep(300L);
        }
        throw new IllegalStateException("配置未及时生效，请稍后刷新或查看模块日志");
    }

    private static Map<Integer, SimInfo> readSimSnapshot() throws Exception {
        Map<Integer, SimInfo> bySlot = new LinkedHashMap<>();
        Object subscriptionService = getSubscriptionService();
        boolean queryAvailable = false;
        Throwable lastFailure = null;
        for (int slot = 0; slot < 4; slot++) {
            Object info = null;
            try {
                info = invokeServiceQuery(
                        subscriptionService, "getActiveSubscriptionInfoForSimSlotIndex", slot);
                queryAvailable = true;
            } catch (Throwable error) {
                lastFailure = unwrap(error);
            }

            Integer subId = info == null ? getSubscriptionIdForSlot(slot)
                    : readIntProperty(info, "getSubscriptionId");
            if (subId != null && subId >= 0 && info == null) {
                try {
                    info = invokeServiceQuery(subscriptionService, "getActiveSubscriptionInfo", subId);
                    queryAvailable = true;
                } catch (Throwable error) {
                    lastFailure = unwrap(error);
                }
            }
            if (subId == null || subId < 0) continue;

            Integer reportedSlot = info == null ? null : readIntProperty(info, "getSimSlotIndex");
            String displayName = info == null ? "" : readTextProperty(info, "getDisplayName");
            String carrierName = info == null ? "" : readTextProperty(info, "getCarrierName");
            String name = !displayName.isEmpty() ? displayName : carrierName;
            int resolvedSlot = reportedSlot != null && reportedSlot >= 0 ? reportedSlot : slot;
            bySlot.put(resolvedSlot, new SimInfo(resolvedSlot, subId, name));
        }
        if (!queryAvailable && bySlot.isEmpty() && lastFailure != null) {
            throw new IllegalStateException("无法读取 SIM 订阅服务: " + userMessage(lastFailure));
        }
        return bySlot;
    }

    private static Object getSubscriptionService() throws Exception {
        return getBinderInterface(
                "isub",
                "com.android.internal.telephony.ISub$Stub",
                "SIM 订阅服务");
    }

    private static Object getBinderInterface(
            String serviceName, String stubClassName, String displayName) throws Exception {
        Class<?> serviceManager = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) serviceManager.getMethod("getService", String.class)
                .invoke(null, serviceName);
        if (binder == null) throw new IllegalStateException(displayName + "尚未启动，请稍后重试");
        Class<?> stub = Class.forName(stubClassName);
        Object service = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        if (service == null) throw new IllegalStateException(displayName + "接口不可用");
        return service;
    }

    private static Object invokeServiceQuery(Object target, String methodName, int value)
            throws Exception {
        boolean found = false;
        Throwable lastFailure = null;
        for (Method method : target.getClass().getMethods()) {
            Class<?>[] parameterTypes = method.getParameterTypes();
            if (!methodName.equals(method.getName()) || parameterTypes.length == 0
                    || parameterTypes[0] != int.class) {
                continue;
            }
            found = true;
            for (String callingPackage : new String[] {"com.android.shell", null}) {
                Object[] arguments = buildQueryArguments(parameterTypes, value, callingPackage);
                if (arguments == null) continue;
                try {
                    return invokeWithTimeout(method, target, arguments);
                } catch (Throwable error) {
                    lastFailure = unwrap(error);
                }
            }
        }
        if (!found) throw new NoSuchMethodException(methodName + " 接口不存在");
        if (lastFailure == null) {
            throw new NoSuchMethodException(methodName + " 参数签名不受支持");
        }
        throw new IllegalStateException(methodName + " 调用失败: " + userMessage(lastFailure));
    }

    private static Object[] buildQueryArguments(
            Class<?>[] parameterTypes, int value, String callingPackage) {
        Object[] arguments = new Object[parameterTypes.length];
        int stringIndex = 0;
        for (int index = 0; index < parameterTypes.length; index++) {
            Class<?> type = parameterTypes[index];
            if (index == 0 && type == int.class) {
                arguments[index] = value;
            } else if (type == String.class) {
                arguments[index] = stringIndex++ == 0 ? callingPackage : null;
            } else if (type == boolean.class) {
                arguments[index] = false;
            } else if (type == int.class) {
                arguments[index] = 0;
            } else if (type == long.class) {
                arguments[index] = 0L;
            } else if (type.isPrimitive()) {
                return null;
            } else {
                arguments[index] = null;
            }
        }
        return arguments;
    }

    private static Object invokeWithTimeout(
            Method method, Object target, Object... arguments) throws Exception {
        FutureTask<Object> task = new FutureTask<>(() -> method.invoke(target, arguments));
        Thread thread = new Thread(task, "nrfr-binder-" + method.getName());
        thread.setDaemon(true);
        thread.start();
        try {
            return task.get(10, TimeUnit.SECONDS);
        } catch (TimeoutException error) {
            task.cancel(true);
            throw new IllegalStateException(method.getName() + " 响应超时");
        } catch (ExecutionException error) {
            Throwable cause = unwrap(error.getCause());
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IllegalStateException(userMessage(cause), cause);
        }
    }

    private static Integer getSubscriptionIdForSlot(int slot) {
        try {
            Class<?> manager = Class.forName("android.telephony.SubscriptionManager");
            for (String methodName : new String[] {"getSubscriptionId", "getSubId"}) {
                try {
                    Method method = manager.getDeclaredMethod(methodName, int.class);
                    method.setAccessible(true);
                    Object result = method.invoke(null, slot);
                    if (result instanceof Integer) return (Integer) result;
                    if (result instanceof int[] && ((int[]) result).length > 0) {
                        return ((int[]) result)[0];
                    }
                } catch (ReflectiveOperationException ignored) {
                    // Try the next platform signature.
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // The ISub slot query above remains the primary path.
        }
        return null;
    }

    private static Integer readIntProperty(Object target, String methodName) {
        try {
            Object value = target.getClass().getMethod(methodName).invoke(target);
            return value instanceof Integer ? (Integer) value : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static String readTextProperty(Object target, String methodName) {
        try {
            Object value = target.getClass().getMethod(methodName).invoke(target);
            return value == null ? "" : value.toString().trim();
        } catch (ReflectiveOperationException ignored) {
            return "";
        }
    }

    private static Properties loadProperties() throws Exception {
        Properties properties = new Properties();
        if (CONFIG_FILE.isFile()) {
            try (FileInputStream input = new FileInputStream(CONFIG_FILE)) {
                properties.load(input);
            }
        }
        return properties;
    }

    private static void saveSlotConfig(int slot, String country, String carrier) throws Exception {
        Properties properties = loadProperties();
        properties.setProperty(slotKey(slot, "enabled"), "true");
        properties.setProperty(slotKey(slot, "country"), country);
        properties.setProperty(slotKey(slot, "carrier"), carrier);
        storeProperties(properties);
    }

    private static void clearSlotConfig(int slot) throws Exception {
        Properties properties = loadProperties();
        properties.remove(slotKey(slot, "enabled"));
        properties.remove(slotKey(slot, "country"));
        properties.remove(slotKey(slot, "carrier"));
        storeProperties(properties);
    }

    private static void storeProperties(Properties properties) throws Exception {
        if (!CONFIG_DIR.isDirectory() && !CONFIG_DIR.mkdirs()) {
            throw new IllegalStateException("无法创建模块配置目录");
        }
        File temporary = new File(CONFIG_DIR, "config.properties.tmp");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            properties.store(output, "Nrfr root module configuration");
            output.getFD().sync();
        }
        if (CONFIG_FILE.exists() && !CONFIG_FILE.delete()) {
            throw new IllegalStateException("无法更新模块配置");
        }
        if (!temporary.renameTo(CONFIG_FILE)) {
            throw new IllegalStateException("无法保存模块配置");
        }
        android.system.Os.chmod(CONFIG_FILE.getAbsolutePath(), 0600);
    }

    private static String buildSlotSignature(Map<Integer, SimInfo> simsBySlot) {
        List<SimInfo> sims = new ArrayList<>(simsBySlot.values());
        Collections.sort(sims, Comparator.comparingInt(value -> value.slot));
        StringBuilder result = new StringBuilder();
        for (SimInfo sim : sims) {
            if (result.length() > 0) result.append(',');
            result.append(sim.slot).append(':').append(sim.subId);
        }
        return result.toString();
    }

    private static int parseSlot(String value) {
        int slot;
        try {
            slot = Integer.parseInt(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("无效卡槽");
        }
        if (slot < 0 || slot > 3) throw new IllegalArgumentException("无效卡槽");
        return slot;
    }

    private static String decodeBase64Url(String value) {
        try {
            return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("运营商名称编码无效");
        }
    }

    private static String slotKey(int slot, String field) {
        return "slot." + slot + "." + field;
    }

    private static void requireRoot() {
        if (Process.myUid() != Process.ROOT_UID) {
            throw new SecurityException("后端必须由 KernelSU/APatch 以 root 身份运行");
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current instanceof InvocationTargetException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static String userMessage(Throwable error) {
        if (error == null) return "未知错误";
        if (error instanceof NullPointerException) {
            return "电话服务返回了无效结果，请稍后重试";
        }
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) return error.getClass().getSimpleName();
        return message.split("\\R", 2)[0];
    }

    private static String jsonEscape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\b", "\\b")
                .replace("\f", "\\f")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String jsonArray(List<String> values) {
        StringBuilder result = new StringBuilder("[");
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) result.append(',');
            result.append('\"').append(jsonEscape(values.get(index))).append('\"');
        }
        return result.append(']').toString();
    }

    private static final class SimInfo {
        final int slot;
        final int subId;
        final String carrierName;

        SimInfo(int slot, int subId, String carrierName) {
            this.slot = slot;
            this.subId = subId;
            this.carrierName = carrierName == null ? "" : carrierName;
        }
    }
}
