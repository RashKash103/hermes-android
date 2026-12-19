package io.github.rashkash103.hermes.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.rashkash103.hermes.push.PushRegistrar
import io.github.rashkash103.hermes.push.UnifiedPushRegistrar
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PushModule {
  @Provides
  @Singleton
  fun pushRegistrar(@ApplicationContext context: Context): PushRegistrar = UnifiedPushRegistrar(context)
}
