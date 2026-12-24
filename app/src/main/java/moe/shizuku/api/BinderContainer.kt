package moe.shizuku.api

import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable

/** El sobre en el que Shizuku manda su conexión. Android lo busca por este nombre exacto: por eso vive en este paquete. */
class BinderContainer(val binder: IBinder?) : Parcelable {
    override fun describeContents() = 0
    override fun writeToParcel(p: Parcel, flags: Int) { p.writeStrongBinder(binder) }

    companion object {
        @JvmField val CREATOR = object : Parcelable.Creator<BinderContainer> {
            override fun createFromParcel(p: Parcel) = BinderContainer(p.readStrongBinder())
            override fun newArray(n: Int) = arrayOfNulls<BinderContainer>(n)
        }
    }
}
