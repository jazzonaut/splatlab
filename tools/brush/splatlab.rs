//! Headless training entry point for SplatLab's x86_64 Android prototype.
use brush_process::{DataSource, message::{ProcessMessage, TrainMessage}};
use jni::{EnvUnowned, objects::{JObject, JString}};
use std::sync::{Mutex, OnceLock, atomic::{AtomicI32, Ordering}};
use tokio::runtime::Runtime;
use tokio_stream::StreamExt;

static RUNNING: Mutex<()> = Mutex::new(());
static STEP: AtomicI32 = AtomicI32::new(0);
static RUNTIME: OnceLock<Runtime> = OnceLock::new();
static DEVICE: tokio::sync::OnceCell<brush_process::ProcessDevice> = tokio::sync::OnceCell::const_new();

#[unsafe(no_mangle)]
extern "system" fn Java_splatlab_android_NativeTrainer_progress(
    _: EnvUnowned<'_>, _: JObject<'_>,
) -> i32 {
    STEP.load(Ordering::Relaxed)
}

#[unsafe(no_mangle)]
extern "system" fn Java_splatlab_android_NativeTrainer_train<'a>(
    mut env: EnvUnowned<'a>, _: JObject<'a>, folder: JString<'a>, steps: i32,
) -> i32 {
    env.with_env(|env| -> Result<i32, jni::errors::Error> {
        let path = folder.try_to_string(env)?;
        let Ok(_lock) = RUNNING.try_lock() else { return Ok(-1) };
        STEP.store(0, Ordering::Relaxed);
        android_logger::init_once(android_logger::Config::default().with_max_level(log::LevelFilter::Info));
        let rt = RUNTIME.get_or_init(|| tokio::runtime::Builder::new_multi_thread()
            .worker_threads(3).enable_all().build().expect("trainer runtime"));
        // Poll the training future on a Tokio worker with its own stack.
        let result = rt.block_on(rt.spawn(run(path, steps)));
        match result {
            Ok(Ok(winner)) => Ok(winner),
            error => {
                log::error!("SplatLab training failed: {error:?}");
                Ok(-1)
            }
        }
    }).resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}

async fn run(folder: String, steps: i32) -> anyhow::Result<i32> {
    let dir = std::path::PathBuf::from(&folder);
    let cancel = dir.join("cancel");
    let device = DEVICE.get_or_init(brush_process::burn_init_setup).await;
    let mut process = brush_process::create_process_with_device(
        DataSource::Path(folder), device.clone(), move |config| async move {
            // Refuse to fall back to upstream defaults if args.txt was invalid.
            (config.train_config.total_train_iters == steps as u32 &&
                config.train_config.max_splats <= 16384 &&
                config.train_config.lod_levels == 0).then_some(config)
        });
    let mut winner = 0;
    while let Some(message) = process.stream.next().await {
        if cancel.exists() { return Ok(0); }
        match message? {
            ProcessMessage::TrainMessage(TrainMessage::TrainStep { iter, .. }) => {
                STEP.store(iter as i32, Ordering::Relaxed);
            }
            ProcessMessage::TrainMessage(TrainMessage::SelectedCheckpoint { iter, .. }) => {
                winner = iter as i32;
            }
            ProcessMessage::TrainMessage(TrainMessage::DoneTraining) if winner > 0 => return Ok(winner),
            ProcessMessage::Warning { error } => log::warn!("SplatLab: {error}"),
            _ => {}
        }
    }
    anyhow::bail!("Training ended without a selected checkpoint")
}
