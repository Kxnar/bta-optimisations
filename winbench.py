"""Launch one benchmark on a private Win32 desktop without switching to it."""
import ctypes as c
from ctypes import wintypes as w
import msvcrt
import os
import shutil
import subprocess
import uuid


class Startup(c.Structure):
    _fields_ = [('cb', w.DWORD), ('reserved', w.LPWSTR), ('desktop', w.LPWSTR),
                ('title', w.LPWSTR), ('geometry', w.DWORD * 7), ('flags', w.DWORD),
                ('show', w.WORD), ('reservedSize', w.WORD), ('reservedData', w.LPVOID),
                ('stdin', w.HANDLE), ('stdout', w.HANDLE), ('stderr', w.HANDLE)]


class Process(c.Structure):
    _fields_ = [('process', w.HANDLE), ('thread', w.HANDLE),
                ('pid', w.DWORD), ('tid', w.DWORD)]


def run(command, game, env, log, timeout):
    user = c.WinDLL('user32', use_last_error=True)
    kernel = c.WinDLL('kernel32', use_last_error=True)
    user.CreateDesktopW.restype = w.HANDLE
    user.CreateDesktopW.argtypes = [w.LPCWSTR, w.LPCWSTR, w.LPVOID, w.DWORD, w.DWORD, w.LPVOID]
    user.CloseDesktop.argtypes = [w.HANDLE]
    kernel.CreateProcessW.argtypes = [w.LPCWSTR, w.LPWSTR, w.LPVOID, w.LPVOID, w.BOOL,
                                     w.DWORD, w.LPVOID, w.LPCWSTR, c.POINTER(Startup), c.POINTER(Process)]
    kernel.CloseHandle.argtypes = [w.HANDLE]
    kernel.WaitForSingleObject.argtypes = [w.HANDLE, w.DWORD]
    kernel.WaitForSingleObject.restype = w.DWORD
    kernel.TerminateProcess.argtypes = [w.HANDLE, w.UINT]
    kernel.GetExitCodeProcess.argtypes = [w.HANDLE, c.POINTER(w.DWORD)]
    java = shutil.which(command[0])
    if not java:
        raise FileNotFoundError(command[0])
    name = 'BtaBench' + uuid.uuid4().hex
    desktop = user.CreateDesktopW(name, None, None, 0, 0x01ff, None)
    if not desktop:
        raise c.WinError(c.get_last_error())
    try:
        start, proc = Startup(), Process()
        start.cb, start.desktop, start.flags = c.sizeof(start), name, 0x100  # STARTF_USESTDHANDLES
        args = c.create_unicode_buffer(subprocess.list2cmdline(command))
        block = c.create_unicode_buffer(''.join(f'{k}={v}\0' for k, v in sorted(env.items())))
        with open(os.devnull, 'rb') as null:
            start.stdin = msvcrt.get_osfhandle(null.fileno())
            start.stdout = start.stderr = msvcrt.get_osfhandle(log.fileno())
            os.set_handle_inheritable(start.stdin, True)
            os.set_handle_inheritable(start.stdout, True)
            try:
                # CREATE_UNICODE_ENVIRONMENT | CREATE_NO_WINDOW
                if not kernel.CreateProcessW(java, args, None, None, True, 0x08000400, block,
                                             str(game), c.byref(start), c.byref(proc)):
                    raise c.WinError(c.get_last_error())
            finally:
                os.set_handle_inheritable(start.stdout, False)
        kernel.CloseHandle(proc.thread)
        try:
            result = kernel.WaitForSingleObject(proc.process, timeout * 1000)
            if result == 258:
                if not kernel.TerminateProcess(proc.process, 124):
                    raise c.WinError(c.get_last_error())
                result = kernel.WaitForSingleObject(proc.process, 10000)
            if result != 0:
                raise OSError(f'Win32 wait failed ({result})')
            code = w.DWORD()
            if not kernel.GetExitCodeProcess(proc.process, c.byref(code)):
                raise c.WinError(c.get_last_error())
            return code.value
        finally:
            kernel.CloseHandle(proc.process)
    finally:
        user.CloseDesktop(desktop)
