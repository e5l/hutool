package kotlin.reflect;

/**
 * 测试替身：仅用于 {@link cn.hutool.core.lang.func.KotlinLambdaMetaTest}。
 * <p>
 * hutool 通过接口全限定名 {@code "kotlin.reflect.KFunction"} 判定 Kotlin 方法引用，因此忠实的测试替身
 * 必须以该全限定名存在。此接口只声明 hutool 反射调用到的方法，不引入对 Kotlin 的依赖。生产代码不依赖本接口。
 */
public interface KFunction {
	String getName();

	Object getOwner();
}
