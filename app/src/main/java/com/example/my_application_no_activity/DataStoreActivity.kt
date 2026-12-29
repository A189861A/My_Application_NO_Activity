package com.example.my_application_no_activity

import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/*
* ① 创建 DataStore 实例（必须写在【类外面】的顶层扩展属性）。
* preferencesDataStore(name = "user_prefs")：
*   - name：存储文件名（实际保存在 /data/data/<包名>/files/datastore/user_prefs.preferences）
*   - 整个 App 只能对同一个 name 声明一次，所以写成顶层 private val，全 App 复用。
*
* ⚠️ 为什么不能声明在 Activity 类里当成员属性？
*   这个委托在【取值时】会调用 context.getApplicationContext()。
*   如果声明为 Activity 的成员属性，并被其他成员属性（如 Flow）在构造函数阶段引用，
*   此时 Activity 还没和 Context 绑定（attach 在构造之后），会抛 NullPointerException：
*     "Unable to instantiate activity ... getApplicationContext() on a null object reference"
*   放在顶层、在 onCreate 之后使用，Context 已就绪，就没有这个问题。
* 用法：任意处 this.dataStore（Activity 本身就是 Context）。
* */
private val Context.dataStore by preferencesDataStore(name = "user_prefs")

/*
* DataStore 是 Android Jetpack 推出的**数据存储方案**，用于替代旧的 SharedPreferences。
* 两种类型：
*   1. Preferences DataStore（本 Demo 使用）：按 key-value 存，不需要预定义数据结构，
*      用法和 SharedPreferences 类似，但类型安全、支持 Flow 观察。
*   2. Proto DataStore：按自定义的 Protocol Buffer 数据结构存，类型更严格（需要写 schema）。
*
* 相比 SharedPreferences 的优势：
*   - 异步读写：所有操作都是挂起函数 / Flow，不阻塞主线程（SP 的 apply/commit 在主线程有隐患）。
*   - 类型安全：存取必须用指定的 Key 类型（stringPreferencesKey 等），取错类型编译期就报错。
*   - 事务式更新：edit {} 块内的修改是原子的，不会写到一半崩溃丢数据。
*   - 自动回调：数据变化时 Flow 自动收到新值（SP 要靠 OnSharedPreferenceChangeListener）。
* */
class DataStoreActivity : AppCompatActivity() {
    /*
    * ② 定义 Key。
    * DataStore 不接收裸字符串当 key，必须用 xxxPreferencesKey("key名") 创建类型化 Key：
    *   - stringPreferencesKey  → String
    *   - intPreferencesKey     → Int
    *   - double/long/float/booleanPreferencesKey ...
    * 好处：取值时类型由 Key 决定，不会把 String 当 Int 读出 ClassCastException。
    * */
    private object Keys {
        val NAME = stringPreferencesKey("name")
        val AGE = intPreferencesKey("age")
    }

    private lateinit var etName: EditText
    private lateinit var etAge: EditText
    private lateinit var tvResult: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_data_store)

        etName = findViewById(R.id.etName)
        etAge = findViewById(R.id.etAge)
        tvResult = findViewById(R.id.tvResult)

        findViewById<Button>(R.id.btnSave).setOnClickListener { save() }
        findViewById<Button>(R.id.btnClear).setOnClickListener { clear() }

        // 进入页面就观察数据：Flow 会立即发出当前值，之后每次 保存/清除 自动刷新界面
        observeUser()
    }

    /*
    * ③ 写入：edit { }
    * edit 是挂起函数，在协程里调用。
    * 块内通过 MutablePreferences 修改，函数返回时**自动一次性提交**（事务性，不会写一半）。
    * 旧数据默认保留，只覆盖你修改的 key。
    * */
    private fun save() {
        val name = etName.text.toString()
        val age = etAge.text.toString().toIntOrNull() ?: 0

        lifecycleScope.launch {
            // prefs 是 dataStore.edit { } 这个lambda 的唯一参数.
            dataStore.edit { prefs -> // ← prefs 是 lambda 的参数，由 edit 函数传进来
                prefs[Keys.NAME] = name
                prefs[Keys.AGE] = age
            }
            Toast.makeText(this@DataStoreActivity, "已保存", Toast.LENGTH_SHORT).show()
        }
    }

    /*
    * ④ 读取方式一：Flow 持续观察（推荐）
    * dataStore.data 是一个 Flow<Preferences>：每当数据变化都会自动发出新值。
    * map：把 Preferences 转成我们关心的数据类/字符串。
    * collect：在协程里收集，每次数据变化都会回调 —— 相当于 SP 的监听器的升级版。
    *
    * ⚠️ userFlow 用【函数】而不是成员属性，原因同上：
    *   成员属性会在 Activity 构造函数阶段初始化，那时 Context 还没绑定好。
    *   包成函数，在 onCreate 之后调用才是安全时机。
    * */
    private fun observeUser() {
        lifecycleScope.launch {
            userFlow().collect { user ->
                showResult(user)
                delay(4000)
                Toast.makeText(this@DataStoreActivity, "已更新", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun userFlow(): Flow<String> = dataStore.data
        .map { prefs ->
            val name = prefs[Keys.NAME] ?: "未设置"
            val age = prefs[Keys.AGE] ?: 0
            "姓名：$name\n年龄：$age"
        }

    /*
    * ⑤ 读取方式二：一次性读取 —— userFlow().first()
    * .first()：取 Flow 的第一个值然后结束 —— 适合"只要当前值，不需要持续观察"的场景。
    * 用法（在协程里）：
    *     lifecycleScope.launch {
    *         val text = userFlow().first()
    *         showResult(text)
    *     }
    * */

    /*
    * ⑥ 清除：edit 里不赋值，直接 remove 或清空整个文件。
    * */
    private fun clear() {
        lifecycleScope.launch {
            dataStore.edit { prefs ->
                // prefs.remove(Keys.NAME)   // 只删某一个 key
                prefs.clear()               // 清空整个文件
            }
            Toast.makeText(this@DataStoreActivity, "已清除", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showResult(text: String) {
        tvResult.text = text
    }
}
