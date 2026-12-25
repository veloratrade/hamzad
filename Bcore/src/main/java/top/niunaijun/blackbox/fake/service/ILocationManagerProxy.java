package top.niunaijun.blackbox.fake.service;

import android.app.PendingIntent;
import android.content.Context;
import android.location.LocationManager;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import black.android.location.BRILocationManagerStub;
import black.android.location.provider.BRProviderProperties;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.location.BLocation;
import top.niunaijun.blackbox.fake.location.FakeLocationPendingIntentDispatcher;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;


public class ILocationManagerProxy extends BinderInvocationStub {
    public static final String TAG = "ILocationManagerProxy";

    /**
     * Coherent location state reported to the copy. Fake-location on means on.
     * GMS always sees location ON (providers enabled, location_mode=3 in Settings):
     * coherent-OFF still crashlooped newer GMS (API 35/36/37 soak, highpool
     * IllegalStateException / DeadObject, LocationServices unavailable) even with
     * settings spoofed, so GMS gets the state a real phone with location on has.
     * No host location is forwarded either way: last/current stay null and update
     * registration stays blocked when fake-location is off.
     */
    static boolean locationReportedOn() {
        if (BLocationManager.isFakeLocationEnable()) return true;
        return "com.google.android.gms".equals(BActivityThread.getAppPackageName());
    }

    public ILocationManagerProxy() {
        super(BRServiceManager.get().getService(Context.LOCATION_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRILocationManagerStub.get().asInterface(BRServiceManager.get().getService(Context.LOCATION_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.LOCATION_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {

        MethodParameterUtils.replaceFirstAppPkg(args);
        
        
        // No GMS special-case here: returning null for boolean-returning
        // register/request calls unboxes to an NPE inside newer GMS. The hooks
        // below answer coherently (null last location, registration accepted
        // but never forwarded to the host when fake-location is off).

        // Privacy-first: if fake-location disabled, avoid accidentally falling through to the host
        // for location getters / update registration that may not have explicit @ProxyMethod hooks
        // on some OEM/framework builds.
        try {
            if (!BLocationManager.isFakeLocationEnable() && method != null) {
                String n = method.getName();
                if ("getLastLocation".equals(n) || "getLastKnownLocation".equals(n)) {
                    return null;
                }
                if ("requestLocationUpdates".equals(n) || "registerLocationListener".equals(n) || "getCurrentLocation".equals(n)) {
                    return defaultReturn(method);
                }
            }
        } catch (Throwable ignored) {
        }
        
        return super.invoke(proxy, method, args);
    }

    private static Object defaultReturn(Method method) {
        if (method == null) {
            return null;
        }
        Class<?> rt = method.getReturnType();
        if (rt == null || rt == Void.TYPE) {
            return null;
        }
        if (rt == Boolean.TYPE) {
            return true;
        }
        if (rt == Integer.TYPE) {
            return 0;
        }
        if (rt == Long.TYPE) {
            return 0L;
        }
        if (rt == Float.TYPE) {
            return 0f;
        }
        if (rt == Double.TYPE) {
            return 0d;
        }
        if (rt == Short.TYPE) {
            return (short) 0;
        }
        if (rt == Byte.TYPE) {
            return (byte) 0;
        }
        if (rt == Character.TYPE) {
            return (char) 0;
        }
        return null;
    }

    private static String safeGetInterfaceDescriptor(IBinder binder) {
        if (binder == null) {
            return null;
        }
        try {
            return binder.getInterfaceDescriptor();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean looksLikeLocationListener(IBinder binder) {
        String desc = safeGetInterfaceDescriptor(binder);
        return desc != null && (desc.contains("ILocationListener") || desc.contains("location.ILocationListener"));
    }

    private static IBinder findBestBinderCandidate(Object[] args) {
        if (args == null) {
            return null;
        }
        IBinder firstBinder = null;
        for (Object arg : args) {
            if (arg == null) {
                continue;
            }
            IBinder b = null;
            if (arg instanceof IInterface) {
                try {
                    b = ((IInterface) arg).asBinder();
                } catch (Throwable ignored) {
                }
            } else if (arg instanceof IBinder) {
                b = (IBinder) arg;
            }
            if (b == null) {
                continue;
            }
            if (firstBinder == null) {
                firstBinder = b;
            }
            if (looksLikeLocationListener(b)) {
                return b;
            }
        }
        return firstBinder;
    }

    private static PendingIntent findPendingIntent(Object[] args) {
        if (args == null) {
            return null;
        }
        for (Object arg : args) {
            if (arg instanceof PendingIntent) {
                return (PendingIntent) arg;
            }
        }
        return null;
    }

    @ProxyMethod("registerGnssStatusCallback")
    public static class RegisterGnssStatusCallback extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Fake-off: no GNSS status will ever be delivered; say so instead of
            // registering a callback GMS then waits on forever.
            return locationReportedOn();
        }
    }

    @ProxyMethod("getLastLocation")
    public static class GetLastLocation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                BLocation loc = BLocationManager.get().getLocation(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
                return loc != null ? loc.convert2SystemLocation() : null;
            }
            // Privacy-first default: do not forward host location when fake-location disabled.
            return null;
        }
    }

    @ProxyMethod("getLastKnownLocation")
    public static class GetLastKnownLocation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                BLocation loc = BLocationManager.get().getLocation(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
                return loc != null ? loc.convert2SystemLocation() : null;
            }
            return null;
        }
    }

    @ProxyMethod("requestLocationUpdates")
    public static class RequestLocationUpdates extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                IBinder binder = findBestBinderCandidate(args);
                if (binder != null) {
                    BLocationManager.get().requestLocationUpdates(binder);
                    return defaultReturn(method);
                }

                PendingIntent pendingIntent = findPendingIntent(args);
                if (pendingIntent != null) {
                    FakeLocationPendingIntentDispatcher.register(pendingIntent);
                    return defaultReturn(method);
                }

                // Fake location enabled, but no supported callback type found.
                return defaultReturn(method);
            }
            // Privacy-first: do not register for host location updates when fake disabled.
            return defaultReturn(method);
        }
    }

    @ProxyMethod("registerLocationListener")
    public static class RegisterLocationListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (BLocationManager.isFakeLocationEnable()) {
                IBinder binder = findBestBinderCandidate(args);
                if (binder != null) {
                    BLocationManager.get().requestLocationUpdates(binder);
                    return defaultReturn(method);
                }

                PendingIntent pendingIntent = findPendingIntent(args);
                if (pendingIntent != null) {
                    FakeLocationPendingIntentDispatcher.register(pendingIntent);
                    return defaultReturn(method);
                }

                return defaultReturn(method);
            }
            return defaultReturn(method);
        }
    }

    @ProxyMethod("getCurrentLocation")
    public static class GetCurrentLocation extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                // Privacy-first: avoid forwarding to host.
                return defaultReturn(method);
            }

            BLocation loc = BLocationManager.get().getLocation(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
            if (loc == null) {
                return defaultReturn(method);
            }
            android.location.Location sys = loc.convert2SystemLocation();

            // Best-effort: deliver to any callback-ish binder in args (modern API).
            Object callback = null;
            if (args != null) {
                for (Object arg : args) {
                    if (arg instanceof IInterface) {
                        String desc = safeGetInterfaceDescriptor(((IInterface) arg).asBinder());
                        if (desc != null && desc.contains("ILocationCallback")) {
                            callback = arg;
                            break;
                        }
                    }
                }
            }
            if (callback != null) {
                try {
                    for (Method m : callback.getClass().getMethods()) {
                        if (m == null) {
                            continue;
                        }
                        if (!"onLocation".equals(m.getName()) && !"onLocationResult".equals(m.getName()) && !"onLocationChanged".equals(m.getName())) {
                            continue;
                        }
                        Class<?>[] p = m.getParameterTypes();
                        if (p == null || p.length != 1) {
                            continue;
                        }
                        if (p[0] == android.location.Location.class) {
                            m.invoke(callback, sys);
                            return defaultReturn(method);
                        }
                        if (List.class.isAssignableFrom(p[0])) {
                            m.invoke(callback, Collections.singletonList(sys));
                            return defaultReturn(method);
                        }
                        try {
                            Class<?> sliceClass = black.android.content.pm.BRParceledListSlice.getRealClass();
                            if (sliceClass != null && p[0] == sliceClass) {
                                Object slice = ParceledListSliceCompat.create(Collections.singletonList(sys));
                                m.invoke(callback, slice);
                                return defaultReturn(method);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "getCurrentLocation callback deliver failed: " + t.getMessage());
                }
            }

            // Fallback: if this call used an ILocationListener, register it for periodic updates.
            IBinder binder = findBestBinderCandidate(args);
            if (binder != null) {
                BLocationManager.get().requestLocationUpdates(binder);
            }
            return defaultReturn(method);
        }
    }

    @ProxyMethod("removeUpdates")
    public static class RemoveUpdates extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            PendingIntent pendingIntent = findPendingIntent(args);
            if (pendingIntent != null) {
                FakeLocationPendingIntentDispatcher.unregister(pendingIntent);
            }
            IBinder binder = findBestBinderCandidate(args);
            if (binder != null) {
                BLocationManager.get().removeUpdates(binder);
            }

            // Fake-off: updates were never registered with the host (blocked above), so
            // forwarding removeUpdates would hand the host a listener it never saw.
            return defaultReturn(method);
        }
    }

    @ProxyMethod("getProviderProperties")
    public static class GetProviderProperties extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object providerProperties;
            try {
                providerProperties = method.invoke(who, args);
            } catch (Exception e) {
                if (e.getCause() instanceof SecurityException) {
                    Log.w(TAG, "Location permission denied for getProviderProperties, returning null");
                    return null;
                }
                throw e;
            }
            if (BLocationManager.isFakeLocationEnable()) {
                BRProviderProperties.get(providerProperties)._set_mHasNetworkRequirement(false);
                if (BLocationManager.get().getCell(BActivityThread.getUserId(), BActivityThread.getAppPackageName()) == null) {
                    BRProviderProperties.get(providerProperties)._set_mHasCellRequirement(false);
                }
            }
            return providerProperties;
        }
    }

    @ProxyMethod("isLocationEnabledForUser")
    public static class IsLocationEnabledForUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Virtual environment: prefer "enabled" to avoid framework/service enforcement
            // killing location-dependent SDKs when host location mode is off.
            return locationReportedOn();
        }
    }

    @ProxyMethod("isLocationEnabled")
    public static class IsLocationEnabled extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return locationReportedOn();
        }
    }

    @ProxyMethod("removeGpsStatusListener")
    public static class RemoveGpsStatusListener extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            return 0;
        }
    }

    @ProxyMethod("getBestProvider")
    public static class GetBestProvider extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return locationReportedOn()
                    ? LocationManager.GPS_PROVIDER
                    : LocationManager.PASSIVE_PROVIDER;
        }
    }

    @ProxyMethod("getAllProviders")
    public static class GetAllProviders extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Providers exist whether location is on or off; only enabled-state differs.
            // Same full list as getProviders(false), including fused.
            return Arrays.asList(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER, LocationManager.FUSED_PROVIDER);
        }
    }

    @ProxyMethod("getProviders")
    public static class GetProviders extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            boolean enabledOnly = false;
            if (args != null) {
                for (Object a : args) if (a instanceof Boolean) enabledOnly = (Boolean) a;
            }
            if (locationReportedOn()) {
                return Arrays.asList(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                        LocationManager.PASSIVE_PROVIDER, LocationManager.FUSED_PROVIDER);
            }
            return enabledOnly
                    ? Collections.singletonList(LocationManager.PASSIVE_PROVIDER)
                    : Arrays.asList(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                            LocationManager.PASSIVE_PROVIDER, LocationManager.FUSED_PROVIDER);
        }
    }

    @ProxyMethod("isProviderEnabled")
    public static class IsProviderEnabled extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String provider = args != null && args.length > 0 ? (String) args[0] : null;
            if (!locationReportedOn()) {
                // Coherent location-off, like a real phone with location off: only the
                // passive provider is enabled. Forwarding to the host reported gps/
                // network/fused enabled while isLocationEnabled said false and
                // location_mode=0 -- an impossible state newer GMS (25.08+, API 36/37)
                // checkState-crashes on in gms.persistent (highpool IllegalStateException,
                // crashloop, LocationServices API_UNAVAILABLE in the copy).
                return Objects.equals(provider, LocationManager.PASSIVE_PROVIDER);
            }
            return Objects.equals(provider, LocationManager.GPS_PROVIDER)
                    || Objects.equals(provider, LocationManager.NETWORK_PROVIDER)
                    || Objects.equals(provider, LocationManager.PASSIVE_PROVIDER)
                    || Objects.equals(provider, LocationManager.FUSED_PROVIDER);
        }
    }

    @ProxyMethod("isProviderEnabledForUser")
    public static class isProviderEnabledForUser extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String provider = args != null && args.length > 0 ? (String) args[0] : null;
            if (!locationReportedOn()) {
                // Coherent location-off, like a real phone with location off: only the
                // passive provider is enabled. Forwarding to the host reported gps/
                // network/fused enabled while isLocationEnabled said false and
                // location_mode=0 -- an impossible state newer GMS (25.08+, API 36/37)
                // checkState-crashes on in gms.persistent (highpool IllegalStateException,
                // crashloop, LocationServices API_UNAVAILABLE in the copy).
                return Objects.equals(provider, LocationManager.PASSIVE_PROVIDER);
            }
            return Objects.equals(provider, LocationManager.GPS_PROVIDER)
                    || Objects.equals(provider, LocationManager.NETWORK_PROVIDER)
                    || Objects.equals(provider, LocationManager.PASSIVE_PROVIDER)
                    || Objects.equals(provider, LocationManager.FUSED_PROVIDER);
        }
    }

    @ProxyMethod("setExtraLocationControllerPackageEnabled")
    public static class setExtraLocationControllerPackageEnabled extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("unregisterGnssStatusCallback")
    public static class UnregisterGnssStatusCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // registerGnssStatusCallback above is faked; never forward the unregister.
            return defaultReturn(method);
        }
    }

    @ProxyMethod("registerGnssMeasurementsCallback")
    public static class RegisterGnssMeasurementsCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return method.getReturnType() == Boolean.TYPE ? false : defaultReturn(method);
        }
    }

    @ProxyMethod("registerAntennaInfoListener")
    public static class RegisterAntennaInfoListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return method.getReturnType() == Boolean.TYPE ? false : defaultReturn(method);
        }
    }

    // Registration calls that must never reach the host: forwarding hands it
    // listeners/callbacks under host identity whose results the copy never sees.
    @ProxyMethod("registerGnssNavigationMessageCallback")
    public static class RegisterGnssNavigationMessageCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return method.getReturnType() == Boolean.TYPE ? false : defaultReturn(method);
        }
    }

    @ProxyMethod("unregisterGnssNavigationMessageCallback")
    public static class UnregisterGnssNavigationMessageCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return defaultReturn(method);
        }
    }

    @ProxyMethod("unregisterGnssMeasurementsCallback")
    public static class UnregisterGnssMeasurementsCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return defaultReturn(method);
        }
    }

    @ProxyMethod("addNmeaListener")
    public static class AddNmeaListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return method.getReturnType() == Boolean.TYPE ? false : defaultReturn(method);
        }
    }

    @ProxyMethod("removeNmeaListener")
    public static class RemoveNmeaListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return defaultReturn(method);
        }
    }

    @ProxyMethod("addProximityAlert")
    public static class AddProximityAlert extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return defaultReturn(method);
        }
    }

    @ProxyMethod("sendExtraCommand")
    public static class SendExtraCommand extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return method.getReturnType() == Boolean.TYPE ? false : defaultReturn(method);
        }
    }

    @ProxyMethod("requestFlush")
    public static class RequestFlush extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return defaultReturn(method);
        }
    }

    @ProxyMethod("getGnssCapabilities")
    public static class GetGnssCapabilities extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // Never forward: host identity/capabilities do not belong to the copy.
            // An empty capability set is what a phone without GNSS reports.
            try {
                Class<?> builder = Class.forName("android.location.GnssCapabilities$Builder");
                Object b = builder.getDeclaredConstructor().newInstance();
                return builder.getMethod("build").invoke(b);
            } catch (Throwable t) {
                return null;
            }
        }
    }

    @ProxyMethod("getGnssYearOfHardware")
    public static class GetGnssYearOfHardware extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return 0;
        }
    }

    @ProxyMethod("getGnssHardwareModelName")
    public static class GetGnssHardwareModelName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return null;
        }
    }

    // Provider identity: GMS in the copy IS the fused/network provider and the
    // extra location controller. Forwarding these asked the real system about
    // the host package (args rewritten) -> "not a provider package" (or a
    // SecurityException for READ_DEVICE_CONFIG), contradicting the coherent-ON
    // state above; newer GMS checkState-crashes on that in
    // GoogleLocationManagerChimeraService.onCreate (API 36 highpool
    // IllegalStateException crashloop, API 37 DeadObject storm).
    private static boolean isGmsCopy() {
        return "com.google.android.gms".equals(BActivityThread.getAppPackageName());
    }

    @ProxyMethod("isProviderPackage")
    public static class IsProviderPackage extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            String provider = args != null && args.length > 0 ? (String) args[0] : null;
            return isGmsCopy() && (provider == null
                    || LocationManager.FUSED_PROVIDER.equals(provider)
                    || LocationManager.NETWORK_PROVIDER.equals(provider));
        }
    }

    @ProxyMethod("getProviderPackages")
    public static class GetProviderPackages extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            String provider = args != null && args.length > 0 ? (String) args[0] : null;
            if (isGmsCopy() && (LocationManager.FUSED_PROVIDER.equals(provider)
                    || LocationManager.NETWORK_PROVIDER.equals(provider))) {
                return Collections.singletonList("com.google.android.gms");
            }
            return Collections.emptyList();
        }
    }

    @ProxyMethod("getExtraLocationControllerPackage")
    public static class GetExtraLocationControllerPackage extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            return isGmsCopy() ? "com.google.android.gms" : null;
        }
    }

    @ProxyMethod("isExtraLocationControllerPackageEnabled")
    public static class IsExtraLocationControllerPackageEnabled extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            return locationReportedOn();
        }
    }

    @ProxyMethod("hasProvider")
    public static class HasProvider extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            String provider = args != null && args.length > 0 ? (String) args[0] : null;
            return LocationManager.GPS_PROVIDER.equals(provider)
                    || LocationManager.NETWORK_PROVIDER.equals(provider)
                    || LocationManager.PASSIVE_PROVIDER.equals(provider)
                    || LocationManager.FUSED_PROVIDER.equals(provider);
        }
    }

    // Accept-and-drop: registration/injection calls under their real AIDL names
    // must never forward to the host (host identity, real GNSS/geofence/
    // PendingIntent location into the copy, or SecurityException on a phone
    // where the host lacks the grant). Boolean registrations answer false
    // (not registered), like the existing GNSS callback hooks.
    private abstract static class DropRegistration extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            return method.getReturnType() == Boolean.TYPE ? false : defaultReturn(method);
        }
    }

    @ProxyMethod("addProviderRequestListener") public static class AddProviderRequestListener extends DropRegistration {}
    @ProxyMethod("removeProviderRequestListener") public static class RemoveProviderRequestListener extends DropRegistration {}
    @ProxyMethod("addGnssMeasurementsListener") public static class AddGnssMeasurementsListener extends DropRegistration {}
    @ProxyMethod("removeGnssMeasurementsListener") public static class RemoveGnssMeasurementsListener extends DropRegistration {}
    @ProxyMethod("addGnssNavigationMessageListener") public static class AddGnssNavigationMessageListener extends DropRegistration {}
    @ProxyMethod("removeGnssNavigationMessageListener") public static class RemoveGnssNavigationMessageListener extends DropRegistration {}
    @ProxyMethod("addGnssAntennaInfoListener") public static class AddGnssAntennaInfoListener extends DropRegistration {}
    @ProxyMethod("removeGnssAntennaInfoListener") public static class RemoveGnssAntennaInfoListener extends DropRegistration {}
    @ProxyMethod("registerGnssNmeaCallback") public static class RegisterGnssNmeaCallback extends DropRegistration {}
    @ProxyMethod("unregisterGnssNmeaCallback") public static class UnregisterGnssNmeaCallback extends DropRegistration {}
    @ProxyMethod("registerLocationPendingIntent") public static class RegisterLocationPendingIntent extends DropRegistration {}
    @ProxyMethod("unregisterLocationPendingIntent") public static class UnregisterLocationPendingIntent extends DropRegistration {}
    @ProxyMethod("unregisterLocationListener") public static class UnregisterLocationListener extends DropRegistration {}
    @ProxyMethod("requestGeofence") public static class RequestGeofence extends DropRegistration {}
    @ProxyMethod("removeGeofence") public static class RemoveGeofence extends DropRegistration {}
    @ProxyMethod("requestListenerFlush") public static class RequestListenerFlush extends DropRegistration {}
    @ProxyMethod("requestPendingIntentFlush") public static class RequestPendingIntentFlush extends DropRegistration {}
    @ProxyMethod("injectLocation") public static class InjectLocation extends DropRegistration {}
    @ProxyMethod("addTestProvider") public static class AddTestProvider extends DropRegistration {}
    @ProxyMethod("setTestProviderLocation") public static class SetTestProviderLocation extends DropRegistration {}
    @ProxyMethod("setTestProviderEnabled") public static class SetTestProviderEnabled extends DropRegistration {}
    @ProxyMethod("removeTestProvider") public static class RemoveTestProvider extends DropRegistration {}
    @ProxyMethod("setLocationEnabledForUser") public static class SetLocationEnabledForUser extends DropRegistration {}
    @ProxyMethod("startGnssBatch") public static class StartGnssBatch extends DropRegistration {}
    @ProxyMethod("flushGnssBatch") public static class FlushGnssBatch extends DropRegistration {}
    @ProxyMethod("stopGnssBatch") public static class StopGnssBatch extends DropRegistration {}

    @ProxyMethod("getGnssAntennaInfos")
    public static class GetGnssAntennaInfos extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            return Collections.emptyList();
        }
    }

    @ProxyMethod("getGnssBatchSize")
    public static class GetGnssBatchSize extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            return 0;
        }
    }

    @ProxyMethod("getBackgroundThrottlingWhitelist")
    public static class GetBackgroundThrottlingWhitelist extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) {
            return new String[0];
        }
    }
}
