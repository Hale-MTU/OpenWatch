package tech.mmarca.openwatch.wear.samsung

import android.os.Parcel
import android.os.Parcelable

/**
 * A value as the platform writes one: an int, a float and a long.
 *
 * Its package is not the tests': `Parcel.writeList` writes a value's class
 * name into the bytes, and the recorded callbacks carry this one
 * (`RecordedCallbacks.VALUE_CLASS`). The class keeps the name the recording
 * was made under, whatever package the Samsung client's code moves to.
 */
class RecordedValue(private val value: Int) : Parcelable {

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(value)
        dest.writeFloat(0f)
        dest.writeLong(0L)
    }

    companion object CREATOR : Parcelable.Creator<RecordedValue> {
        override fun createFromParcel(source: Parcel): RecordedValue = RecordedValue(source.readInt()).also {
            source.readFloat()
            source.readLong()
        }

        override fun newArray(size: Int): Array<RecordedValue?> = arrayOfNulls(size)
    }
}
