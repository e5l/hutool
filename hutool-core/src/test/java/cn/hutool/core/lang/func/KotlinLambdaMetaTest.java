package cn.hutool.core.lang.func;

import cn.hutool.core.bean.BeanUtil;
import kotlin.reflect.KFunction;
import kotlin.reflect.KProperty;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.SerializedLambda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 针对 Kotlin 可调用引用解析（{@link KotlinLambdaMeta}）的测试。
 * <p>
 * hutool-core 为纯 Java 构建，无 Kotlin 工具链，无法在此直接编译 Kotlin 引用。因此这里用忠实的测试替身
 * 复现 Kotlin 编译器为可调用引用生成的产物：真实的 {@link SerializedLambda}（其 {@code implMethodName}、
 * 捕获参数、{@code instantiatedMethodType} 取自实测值）与实现了 {@code kotlin.reflect.KProperty} /
 * {@code kotlin.reflect.KFunction} 的替身对象。各用例标注了对应的 Kotlin 版本 / SAM 转换方式。
 * 真实编译器产物的复现工程见 PR 附带的独立 reproducer。
 */
public class KotlinLambdaMetaTest {

	// ---- 目标实体（引用的归属类）----
	public static class User {
		public String getName() {
			return null;
		}
	}

	public static class PermissionDO {
		public int getBizType() {
			return 0;
		}
	}

	private static final String USER_TYPE = "(Lcn/hutool/core/lang/func/KotlinLambdaMetaTest$User;)Ljava/lang/String;";
	private static final String PERMISSION_TYPE = "(Lcn/hutool/core/lang/func/KotlinLambdaMetaTest$PermissionDO;)I";

	// ============================ SerializedLambda（invokedynamic）============================

	@Test
	@DisplayName("属性引用 User::name —— invokedynamic（Kotlin 1.5+ 默认）：捕获 KProperty")
	public void indyPropertyReference() {
		final SerializedLambda lambda = newLambda("getName$lambda$0", USER_TYPE, kProperty("name"));
		final KotlinLambdaMeta meta = KotlinLambdaMeta.ofSerializedLambda(lambda);
		assertEquals("getName", meta.getImplMethodName());
		assertEquals(User.class, meta.getInstantiatedClass());
		assertEquals("name", BeanUtil.getFieldName(meta.getImplMethodName()));
	}

	@Test
	@DisplayName("布尔属性引用 User::isActive —— invokedynamic：属性名保留 is 前缀")
	public void indyBooleanPropertyReference() {
		final SerializedLambda lambda = newLambda("isActive$lambda$0", USER_TYPE, kProperty("isActive"));
		final KotlinLambdaMeta meta = KotlinLambdaMeta.ofSerializedLambda(lambda);
		// name -> getName 规则同样施加于 isActive：getIsActive -> 去 get 还原为 isActive（Kotlin 布尔属性名含 is）
		assertEquals("isActive", BeanUtil.getFieldName(meta.getImplMethodName()));
	}

	@Test
	@DisplayName("Java getter 引用 PermissionDO::getBizType —— invokedynamic（Kotlin 1.2–1.4, 1.6+）：合成适配方法名末段")
	public void indyJavaGetterReference() {
		final SerializedLambda lambda = newLambda("getBizType$lambda$2$getBizType", PERMISSION_TYPE);
		final KotlinLambdaMeta meta = KotlinLambdaMeta.ofSerializedLambda(lambda);
		assertEquals("getBizType", meta.getImplMethodName());
		assertEquals(PermissionDO.class, meta.getInstantiatedClass());
		assertEquals("bizType", BeanUtil.getFieldName(meta.getImplMethodName()));
	}

	@Test
	@DisplayName("普通 Java 方法引用（implMethodName=getName，无 $）—— 返回 null，走原有逻辑")
	public void plainJavaMethodReferenceReturnsNull() {
		final SerializedLambda lambda = newLambda("getName", USER_TYPE);
		assertNull(KotlinLambdaMeta.ofSerializedLambda(lambda));
	}

	@Test
	@DisplayName("普通 Java lambda（implMethodName=lambda$m$0，末段为数字）—— 不误判为 Kotlin，返回 null")
	public void plainJavaLambdaReturnsNull() {
		final SerializedLambda lambda = newLambda("lambda$m$0", USER_TYPE);
		assertNull(KotlinLambdaMeta.ofSerializedLambda(lambda));
	}

	// ============================ class-based SAM（-Xsam-conversions=class / Kotlin <1.6）============================

	@Test
	@DisplayName("属性引用（class-based SAM）：KProperty 保存在包装类字段中，归属类取自 owner")
	public void classBasedPropertyReference() {
		final Object wrapper = new SamWrapperHoldingCallable(kProperty("name"));
		final KotlinLambdaMeta meta = KotlinLambdaMeta.ofClassBasedSam(wrapper);
		assertEquals("getName", meta.getImplMethodName());
		assertEquals(User.class, meta.getInstantiatedClass());
	}

	@Test
	@DisplayName("方法引用（class-based SAM）：KFunction 保存在包装类字段中")
	public void classBasedFunctionReference() {
		final Object wrapper = new SamWrapperHoldingCallable(kFunction("getBizType"));
		final KotlinLambdaMeta meta = KotlinLambdaMeta.ofClassBasedSam(wrapper);
		assertEquals("getBizType", meta.getImplMethodName());
	}

	@Test
	@DisplayName("已知限制：无元数据单例（既无 KProperty/KFunction 字段）—— 返回 null")
	public void classBasedMetadataLessSingletonReturnsNull() {
		assertNull(KotlinLambdaMeta.ofClassBasedSam(new MetadataLessSingleton()));
	}

	// ============================ 通过 LambdaUtil 公共 API 端到端 ============================

	@Test
	@DisplayName("LambdaUtil.getFieldName / getRealClass —— invokedynamic 属性引用端到端")
	public void endToEndIndyPropertyReference() {
		final Func1<User, String> ref = new IndyPropertyRefFunc();
		assertEquals("name", LambdaUtil.getFieldName(ref));
		assertEquals(User.class, LambdaUtil.getRealClass(ref));
	}

	@Test
	@DisplayName("LambdaUtil.getFieldName —— class-based SAM 属性引用端到端")
	public void endToEndClassBasedPropertyReference() {
		final Func1<User, String> ref = new ClassBasedPropertyRefFunc(kProperty("name"));
		assertEquals("name", LambdaUtil.getFieldName(ref));
		assertEquals(User.class, LambdaUtil.getRealClass(ref));
	}

	@Test
	@DisplayName("已知限制：无元数据单例经 LambdaUtil 仍无法解析（保留原异常）")
	public void endToEndMetadataLessSingletonThrows() {
		final Func1<User, String> ref = new MetadataLessSingletonFunc();
		assertThrows(RuntimeException.class, () -> LambdaUtil.getFieldName(ref));
	}

	// ============================ 测试替身 ============================

	private static SerializedLambda newLambda(final String implMethodName, final String instantiatedMethodType,
											  final Object... capturedArgs) {
		return new SerializedLambda(
				KotlinLambdaMetaTest.class,
				"cn/hutool/core/lang/func/Func1", "call", "(Ljava/lang/Object;)Ljava/lang/Object;",
				MethodHandleInfo.REF_invokeStatic,
				"cn/hutool/core/lang/func/KotlinLambdaMetaTest", implMethodName, "(Ljava/lang/Object;)Ljava/lang/Object;",
				instantiatedMethodType, capturedArgs);
	}

	private static KProperty kProperty(final String name) {
		return new FakeKProperty(name, User.class);
	}

	private static KFunction kFunction(final String name) {
		return new FakeKFunction(name, PermissionDO.class);
	}

	/** Kotlin 引用的 owner 是一个提供 getJClass() 的声明容器。 */
	static final class FakeOwner {
		private final Class<?> jClass;

		FakeOwner(final Class<?> jClass) {
			this.jClass = jClass;
		}

		public Class<?> getJClass() {
			return jClass;
		}
	}

	static final class FakeKProperty implements KProperty {
		private final String name;
		private final FakeOwner owner;

		FakeKProperty(final String name, final Class<?> owner) {
			this.name = name;
			this.owner = new FakeOwner(owner);
		}

		@Override
		public String getName() {
			return name;
		}

		@Override
		public Object getOwner() {
			return owner;
		}
	}

	static final class FakeKFunction implements KFunction {
		private final String name;
		private final FakeOwner owner;

		FakeKFunction(final String name, final Class<?> owner) {
			this.name = name;
			this.owner = new FakeOwner(owner);
		}

		@Override
		public String getName() {
			return name;
		}

		@Override
		public Object getOwner() {
			return owner;
		}
	}

	/** class-based SAM 包装类：把被引用的 KProperty/KFunction 保存在字段中，且不含 writeReplace。 */
	static final class SamWrapperHoldingCallable {
		@SuppressWarnings("unused")
		private final Object callable;

		SamWrapperHoldingCallable(final Object callable) {
			this.callable = callable;
		}
	}

	static final class MetadataLessSingleton {
	}

	/** invokedynamic 属性引用替身：含 writeReplace，返回捕获了 KProperty 的 SerializedLambda。 */
	static final class IndyPropertyRefFunc implements Func1<User, String> {
		@Override
		public String call(final User parameter) {
			return null;
		}

		@SuppressWarnings("unused")
		private Object writeReplace() {
			return newLambda("getName$lambda$0", USER_TYPE, new FakeKProperty("name", User.class));
		}
	}

	/** class-based SAM 属性引用替身：无 writeReplace，KProperty 保存在字段中。 */
	static final class ClassBasedPropertyRefFunc implements Func1<User, String> {
		@SuppressWarnings("unused")
		private final KProperty property;

		ClassBasedPropertyRefFunc(final KProperty property) {
			this.property = property;
		}

		@Override
		public String call(final User parameter) {
			return null;
		}
	}

	/** 无元数据单例替身：无 writeReplace、无 KProperty/KFunction 字段。 */
	static final class MetadataLessSingletonFunc implements Func1<User, String> {
		@Override
		public String call(final User parameter) {
			return null;
		}
	}
}
