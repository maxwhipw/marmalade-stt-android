package app.marmalade.stt

import android.content.Intent
import android.os.Parcel
import android.os.Parcelable
import java.lang.reflect.Proxy
import java.net.URLClassLoader

/**
 * An extra of a class only the sending app has (#300): it lives in a class loader of its own, so reading it
 * back throws `BadParcelableException` ("ClassNotFoundException when unmarshalling"), as on a phone.
 */
internal fun foreignExtra(): Parcelable {
    val theirs = URLClassLoader(emptyArray(), Parcelable::class.java.classLoader)
    return Proxy.newProxyInstance(theirs, arrayOf(Parcelable::class.java)) { _, method, _ ->
        if (method.returnType == Int::class.javaPrimitiveType) 0 else null
    } as Parcelable
}

/** This intent as another app's: it went through a parcel, and its extras are still packed. */
internal fun Intent.sent(): Intent {
    val parcel = Parcel.obtain()
    try {
        writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        return Intent.CREATOR.createFromParcel(parcel)
    } finally {
        parcel.recycle()
    }
}
