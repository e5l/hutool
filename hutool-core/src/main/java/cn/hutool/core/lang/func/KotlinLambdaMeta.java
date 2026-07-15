package cn.hutool.core.lang.func;

import cn.hutool.core.util.ClassUtil;
import cn.hutool.core.util.ReflectUtil;

import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Field;

/**
 * 针对 Kotlin 可调用引用（KProperty / KFunction）适配为 hutool 可序列化函数式接口
 * （{@link Func0}、{@link Func1} 等）时的元信息还原。
 * <p>
 * Kotlin 把形如 {@code User::name}（属性引用）或 {@code UserDO::getName}（getter 方法引用）作为 Java 函数式
 * 接口参数传递时，编译器会生成合成适配方法，{@link SerializedLambda#getImplMethodName()} 得到的往往是形如
 * {@code xxx$lambda$0}、{@code xxx$getName} 的合成方法名，无法直接解析出字段名。该类改为从被引用对象本身还原：
 * <ul>
 *     <li>属性引用（KProperty）：其 {@code getName()} 返回属性名，补成 getter 形式（{@code name -> getName}）
 *     交给 {@link cn.hutool.core.bean.BeanUtil#getFieldName(String)} 还原；</li>
 *     <li>getter 方法引用（KFunction）：{@code getName()} 已是方法名（如 {@code getName}），原样返回；</li>
 *     <li>归属类取自 {@code getOwner().getJClass()}，或在 invokedynamic 场景下取自 {@code instantiatedMethodType}。</li>
 * </ul>
 * <p>
 * 全程使用名称匹配（{@code "kotlin.reflect.KProperty"} 等字符串）判定 Kotlin 引用，因此 hutool-core 不会因此
 * 引入对 Kotlin 的编译期依赖。
 * <p>
 * 兼容性：属性引用（{@code Entity::prop}）在 Kotlin 1.2 至 2.4 全部可用；getter 方法引用（{@code JavaDO::getName}）
 * 在 Kotlin 1.2–1.4 与 1.6+ 可用。<b>已知限制</b>：Kotlin 1.5.x（及 {@code -Xsam-conversions=class}）会把 getter
 * 方法引用优化为直接实现函数式接口的单例类，既无 KFunction 元数据也无 {@link SerializedLambda}，因此无法解析；
 * 此时请改用属性引用（{@code Entity::prop}）。
 *
 * @since 5.8.48
 */
class KotlinLambdaMeta {

	private static final String KOTLIN_KPROPERTY = "kotlin.reflect.KProperty";
	private static final String KOTLIN_KFUNCTION = "kotlin.reflect.KFunction";

	/**
	 * 按 lambda 实现类缓存是否存在 writeReplace，避免每次解析都重复 getDeclaredMethod。
	 */
	private static final ClassValue<Boolean> HAS_WRITE_REPLACE = new ClassValue<Boolean>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			try {
				type.getDeclaredMethod("writeReplace");
				return Boolean.TRUE;
			} catch (NoSuchMethodException e) {
				return Boolean.FALSE;
			}
		}
	};

	private final String implMethodName;
	private final Class<?> instantiatedClass;

	private KotlinLambdaMeta(String implMethodName, Class<?> instantiatedClass) {
		this.implMethodName = implMethodName;
		this.instantiatedClass = instantiatedClass;
	}

	/**
	 * 还原后的方法名（getter 形式，如 {@code getName}），可直接交给
	 * {@link cn.hutool.core.bean.BeanUtil#getFieldName(String)} 得到字段名。
	 *
	 * @return 方法名
	 */
	String getImplMethodName() {
		return implMethodName;
	}

	/**
	 * 引用归属的实体类。
	 *
	 * @return 归属类
	 */
	Class<?> getInstantiatedClass() {
		return instantiatedClass;
	}

	/**
	 * 判断给定的函数式接口实现对象是否含有 writeReplace 方法（普通 lambda / 方法引用均有；
	 * Kotlin class-based SAM 包装类没有）。
	 *
	 * @param func 函数式接口实现对象
	 * @return 是否含有 writeReplace
	 */
	static boolean hasWriteReplace(Object func) {
		return HAS_WRITE_REPLACE.get(func.getClass());
	}

	/**
	 * invokedynamic 场景：从 {@link SerializedLambda} 中还原 Kotlin 引用元信息。
	 * <ul>
	 *     <li>属性引用：被捕获的参数中含有 KProperty，字段名取自其 {@code getName()}，归属类取自 instantiatedMethodType；</li>
	 *     <li>Java getter 引用：无捕获参数，合成方法名形如 {@code enclosing$getName}，getter 名取自其末段。</li>
	 * </ul>
	 * 非 Kotlin 引用（普通 Java 方法引用）返回 {@code null}，由调用方走原有解析逻辑。
	 *
	 * @param lambda 解析得到的 SerializedLambda
	 * @return Kotlin 元信息，非 Kotlin 引用时为 {@code null}
	 */
	static KotlinLambdaMeta ofSerializedLambda(SerializedLambda lambda) {
		// 属性引用（KProperty）会被编译为捕获了 KProperty 的 lambda，其 implMethodName 为合成方法名
		for (int i = 0; i < lambda.getCapturedArgCount(); i++) {
			final Object arg = lambda.getCapturedArg(i);
			if (isKotlinProperty(arg)) {
				return new KotlinLambdaMeta(getterName(callableName(arg), true), classFromLambda(lambda));
			}
		}
		// 引用 Java getter（如 UserDO::getName）会编译出形如 enclosing$getName 的合成适配方法，getter 名取自其末段
		final String implMethodName = lambda.getImplMethodName();
		if (implMethodName.indexOf('$') >= 0) {
			final String getter = kotlinGetterAdapterName(implMethodName);
			if (getter != null) {
				return new KotlinLambdaMeta(getter, classFromLambda(lambda));
			}
		}
		// 普通 Java 方法引用
		return null;
	}

	/**
	 * class-based SAM 包装类场景（无 writeReplace）：包装类自身或其字段持有被引用的 KProperty / KFunction。
	 * 未找到 Kotlin 可调用引用时返回 {@code null}。
	 *
	 * @param func 原始函数式接口实现对象
	 * @return Kotlin 元信息，未找到时为 {@code null}
	 */
	static KotlinLambdaMeta ofClassBasedSam(Object func) {
		final Object callable = findKotlinCallableInFields(func);
		if (callable == null) {
			return null;
		}
		return new KotlinLambdaMeta(getterName(callableName(callable), isKotlinProperty(callable)), ownerClass(callable));
	}

	/**
	 * 属性引用的 name 是属性名，需补成 getter 形式（{@code name -> getName}）以便 BeanUtil.getFieldName 还原；
	 * 方法引用的 name 已是 getter 方法名（{@code getName}），原样返回。
	 */
	private static String getterName(String name, boolean isProperty) {
		if (!isProperty) {
			return name;
		}
		return "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
	}

	/**
	 * 调用 Kotlin 可调用引用的 {@code getName()} 取得属性名或方法名。
	 */
	private static String callableName(Object callable) {
		// Kotlin (<1.4) 生成的引用类是非 public 的，反射调用其 public 方法仍需放开访问，ReflectUtil.invoke 会处理
		return (String) ReflectUtil.invoke(callable, "getName");
	}

	/**
	 * 通过 {@code getOwner().getJClass()} 取得引用归属的实体类。
	 * {@code getJClass()} 在有无 kotlin-reflect 时分别由 KClassImpl / ClassReference 提供，均可用。
	 */
	private static Class<?> ownerClass(Object callable) {
		final Object owner = ReflectUtil.invoke(callable, "getOwner");
		return ReflectUtil.invoke(owner, "getJClass");
	}

	/**
	 * 归属类取自 instantiatedMethodType，例如 {@code "(LUser;)Ljava/lang/String;"} -> User。
	 */
	private static Class<?> classFromLambda(SerializedLambda lambda) {
		final String instantiatedMethodType = lambda.getInstantiatedMethodType();
		final String instantiatedType = instantiatedMethodType.substring(2, instantiatedMethodType.indexOf(';')).replace('/', '.');
		return ClassUtil.loadClass(instantiatedType);
	}

	/**
	 * 从 invokedynamic 合成适配方法名中还原 getter 名。
	 * <p>
	 * 仅当方法名含 {@code $} 且末段形如 getXxx/isXxx/setXxx 时才识别，以免影响普通 Java 方法引用
	 * （其 implMethodName 直接就是 getName，无 {@code $}）。
	 */
	private static String kotlinGetterAdapterName(String implMethodName) {
		final int idx = implMethodName.lastIndexOf('$');
		if (idx <= 0) {
			return null;
		}
		final String candidate = implMethodName.substring(idx + 1);
		return isGetterName(candidate) ? candidate : null;
	}

	private static boolean isGetterName(String name) {
		if ((name.startsWith("get") || name.startsWith("set")) && name.length() > 3) {
			return Character.isUpperCase(name.charAt(3));
		}
		if (name.startsWith("is") && name.length() > 2) {
			return Character.isUpperCase(name.charAt(2));
		}
		return false;
	}

	/**
	 * 在对象自身或其字段中查找 Kotlin 的可调用引用（KProperty 或 KFunction）。
	 * 用于 class-based 的 SAM 包装类：Kotlin 将被引用的 KProperty / KFunction 作为包装类的字段保存。
	 */
	private static Object findKotlinCallableInFields(Object func) {
		if (isKotlinCallableReference(func)) {
			return func;
		}
		for (Class<?> clazz = func.getClass(); clazz != null; clazz = clazz.getSuperclass()) {
			for (Field field : clazz.getDeclaredFields()) {
				final Object value;
				try {
					value = ReflectUtil.setAccessible(field).get(func);
				} catch (Throwable e) {
					continue;
				}
				if (isKotlinCallableReference(value)) {
					return value;
				}
			}
		}
		return null;
	}

	private static boolean isKotlinProperty(Object arg) {
		return arg != null && implementsAny(arg.getClass(), KOTLIN_KPROPERTY);
	}

	private static boolean isKotlinCallableReference(Object arg) {
		return arg != null
				&& (implementsAny(arg.getClass(), KOTLIN_KPROPERTY) || implementsAny(arg.getClass(), KOTLIN_KFUNCTION));
	}

	private static boolean implementsAny(Class<?> type, String interfaceName) {
		for (Class<?> clazz = type; clazz != null; clazz = clazz.getSuperclass()) {
			if (implementsInterface(clazz, interfaceName)) {
				return true;
			}
		}
		return false;
	}

	private static boolean implementsInterface(Class<?> clazz, String interfaceName) {
		for (Class<?> anInterface : clazz.getInterfaces()) {
			if (interfaceName.equals(anInterface.getName()) || implementsInterface(anInterface, interfaceName)) {
				return true;
			}
		}
		return false;
	}

}
