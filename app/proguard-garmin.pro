# FORK ADDITION (pshaddad89/DictateKeyboard): Garmin Connect sends IQDevice and IQApp objects to this app
# inside broadcasts and over its service. Android finds the class by the name written in the parcel, which
# R8 can't see, so it must not remove or merge them. The SDK brings no rules of its own.
-keep class com.garmin.android.connectiq.** { *; }
-keep class com.garmin.android.apps.connectmobile.connectiq.** { *; }
-keep class com.garmin.monkeybrains.serialization.** { *; }
