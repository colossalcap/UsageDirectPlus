# Keep line numbers for readable crash reports
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# chartDirect's BarView Adapter extends TypedRecyclerView's SimpleRecyclerViewAdapter
-keep class * extends godau.fynn.typedrecyclerview.TypeHandler {
    <init>();
}
