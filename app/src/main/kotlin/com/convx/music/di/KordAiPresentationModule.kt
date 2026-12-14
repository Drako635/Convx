package com.convx.music.di

import com.convx.music.viewmodels.KordAiChatViewModel
import org.koin.androidx.viewmodel.dsl.viewModel
import org.koin.dsl.module

val kordAiPresentationModule = module {
    viewModel { KordAiChatViewModel(get(), get()) }
}
