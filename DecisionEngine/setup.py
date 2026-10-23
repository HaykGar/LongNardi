from setuptools import setup, Extension
import pybind11
import torch
from torch.utils import cpp_extension
import re
from pathlib import Path

# The engine version (nardi_engine_version), from the one shared version file.
ENGINE_VERSION = re.search(r"^NARDI_ENGINE_VERSION\s*=\s*(\S+)",
                           (Path(__file__).parent / "../shared/version.xcconfig").read_text(), re.M).group(1)

torch_library_dirs = cpp_extension.library_paths()
torch_libraries = ["torch", "torch_cpu", "c10"]
torch_rpaths = [f"-Wl,-rpath,{path}" for path in torch_library_dirs]

ext = Extension(
    name="nardi",
    sources=[
        "bindings.cpp",
        "binding_utils.cpp",
        "lookahead_batch.cpp",
        "mcts_node.cpp",
        "analyzer_line.cpp",  # analyzer line behind the C API
        "counterfactual.cpp",  # counterfactual rollout behind the C API
        "game_record.cpp",  # ADR-0002 serialization of the game record
        "game_review.cpp",  # game review + move captions behind the C API
        "nardi_c_api.cpp",    # plain-C API symbols (for tests/test_c_api.py via ctypes)
        "nardi_core.cpp",     # hand-rolled net (for the test_infer_parity binding)
        "nardi_infer.cpp",
        "nardi_engine.cpp",
        "python_views.cpp",
        "scenario_config.cpp",
        "target_model.cpp",
        "../CoreEngine/Auxilaries.cpp",
        "../CoreEngine/Board.cpp",
        "../CoreEngine/Controller.cpp",
        "../CoreEngine/Game.cpp",
        "../CoreEngine/Monitors.cpp",
        "../CoreEngine/ReaderWriter.cpp",
        "../CoreEngine/TerminalRW.cpp",
        "../CoreEngine/SFMLRW.cpp",
        "../CoreEngine/ScenarioBuilder.cpp",
    ],
    include_dirs=[
        "/opt/homebrew/include",
        pybind11.get_include(),
        *cpp_extension.include_paths(),
        ".",  # project root
    ],
    library_dirs=[
        "/opt/homebrew/lib",
        *torch_library_dirs,
    ],
    libraries=[
        "sfml-graphics",
        "sfml-window",
        "sfml-system",
        *torch_libraries,
    ],
    # NARDI_ENABLE_TORCH -> target_model.cpp uses the LibTorch backend (the iOS
    # build omits it for the hand-rolled net). NARDI_ENABLE_SFML -> the SFML
    # desktop view path compiles (iOS leaves it out).
    define_macros=[("NARDI_ENABLE_TORCH", None), ("NARDI_ENABLE_SFML", None),
                   ("NARDI_ENGINE_VERSION", ENGINE_VERSION)],
    language="c++",
    extra_compile_args=["-std=c++23", "-mmacosx-version-min=10.15"],
    extra_link_args=[
    "-mmacosx-version-min=10.15",
    "-Wl,-rpath,/opt/homebrew/lib",
    *torch_rpaths,
    ]
)

setup(
    name="nardi",
    version="1.0",
    ext_modules=[ext],
)
