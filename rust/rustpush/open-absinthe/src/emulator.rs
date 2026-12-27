//! Runs Apple's NAC validation routines under emulation.
//!
//! Apple will not register a client that cannot produce validation data derived from genuine Apple
//! hardware. Computing it means running Apple's obfuscated attestation code — which is
//! virtualization-obfuscated and cannot be reimplemented. So we run *their* code: the x86_64 slice
//! of `IMDAppleServices` (OS X 10.8.5) is loaded into a Unicorn CPU emulator, its imports are
//! redirected to Rust stubs, and its `NAC*` entry points are called directly.
//!
//! The identity the emulated code reads about "this machine" — via sysctl and the IORegistry — is
//! whatever we choose to answer, which is what lets a phone present a stored Mac's identity without
//! that Mac ever being present. This is a port of pypush's Python emulator
//! (github.com/JJTech0130/pypush, SSPL-1.0); see NOTICE.md.

use std::collections::HashMap;

use unicorn_engine::unicorn_const::{Arch, HookType, MemType, Mode, Prot};
use unicorn_engine::{RegisterX86, Unicorn};

use crate::nac::HardwareConfig;
use crate::AbsintheError;

/// The Apple binary, bundled. It is loaded, not executed by the host: parsed as Mach-O and run
/// inside the emulator. Only the x86_64 slice, ~2.9MB.
static IMD_APPLE_SERVICES: &[u8] = include_bytes!("../IMDAppleServices.x86_64");

const STACK_BASE: u64 = 0x7F00_0000_0000;
const STACK_SIZE: u64 = 0x20_0000;
const HEAP_BASE: u64 = 0x1_0000_0000;
const HEAP_SIZE: u64 = 0x400_0000;
const STUB_BASE: u64 = 0x2_0000_0000;
const STUB_SIZE: u64 = 0x2000;
const XDATA_BASE: u64 = 0x3_0000_0000;
const XDATA_SIZE: u64 = 0x1000;
const RETURN_MAGIC: u64 = 0x4_0000_0000;
const PAGE: u64 = 0x1000;

fn align_down(x: u64) -> u64 { x & !(PAGE - 1) }
fn align_up(x: u64) -> u64 { (x + PAGE - 1) & !(PAGE - 1) }

/// A CoreFoundation value, as seen by the emulated code through an opaque handle.
#[derive(Clone, Debug)]
enum CfValue {
    Str(String),
    Data(Vec<u8>),
    Dict(HashMap<String, u64>),
    Bool(bool),
    Da,
    DaDisk(String),
}

/// A property value inside our synthetic IORegistry.
#[derive(Clone)]
enum Prop {
    Str(String),
    /// A C string as stored in the registry (NUL-terminated bytes).
    CStr(Vec<u8>),
    Bytes(Vec<u8>),
}

/// Everything the emulated Apple code can observe about "this machine", plus the emulator scratch
/// state. Held as Unicorn's user-data so import hooks can reach it.
pub struct Machine {
    heap_next: u64,
    sysctl: HashMap<String, SysctlValue>,
    registry: HashMap<String, HashMap<String, Prop>>,
    universal: HashMap<String, Prop>,
    io_classes: HashMap<String, HashMap<String, Prop>>,
    cf_objects: HashMap<u64, CfValue>,
    io_objects: HashMap<u64, IoObject>,
    io_counter: u64,
    cf_counter: u64,
    stub_names: HashMap<u64, String>,
    rng: u64,
    root_device: String,
    fault: Option<String>,
    /// (addr, end) of the __cfstring section, so constant CFStrings baked into the binary can be
    /// decoded when the code passes them as dictionary/registry keys.
    cfstring_range: (u64, u64),
}

#[derive(Clone)]
enum SysctlValue { Str(String), Int(u64) }

#[derive(Clone)]
enum IoObject {
    Props(HashMap<String, Prop>),
    Iter { entries: Vec<HashMap<String, Prop>>, pos: usize },
}

impl Machine {
    fn from_hardware(hw: &HardwareConfig) -> Self {
        let cstr = |s: &str| Prop::CStr({ let mut v = s.as_bytes().to_vec(); v.push(0); v });

        let mut platform: HashMap<String, Prop> = HashMap::new();
        platform.insert("IOPlatformSerialNumber".into(), Prop::Str(hw.platform_serial_number.clone()));
        platform.insert("IOPlatformUUID".into(), Prop::Str(hw.platform_uuid.clone()));
        platform.insert("board-id".into(), cstr(&hw.board_id));
        platform.insert("model".into(), cstr(&hw.product_name));
        platform.insert("product-name".into(), cstr(&hw.product_name));

        // The obfuscated properties holding the pre-encrypted identifiers, keyed by the exact
        // names Apple's code asks for (documented in HardwareConfig).
        let mut universal = platform.clone();
        universal.insert("Gq3489ugfi".into(), Prop::Bytes(hw.platform_serial_number_enc.clone()));
        universal.insert("Fyp98tpgj".into(), Prop::Bytes(hw.platform_uuid_enc.clone()));
        universal.insert("kbjfrfpoJU".into(), Prop::Bytes(hw.root_disk_uuid_enc.clone()));
        universal.insert("oycqAZloTNDm".into(), Prop::Bytes(hw.rom_enc.clone()));
        universal.insert("abKPld1EcMni".into(), Prop::Bytes(hw.mlb_enc.clone()));
        // The ROM and MLB live in NVRAM, and Apple's code asks for them by their fully-qualified
        // variable names — the Apple NVRAM GUID, a colon, then the name. Registering them bare
        // meant every one of those lookups missed and returned NULL, so the emulated code built
        // validation data without the board serial or the MAC ROM at all. Both spellings are
        // registered; the qualified one is what actually gets asked for.
        const NVRAM_GUID: &str = "4D1EDE05-38C7-4A6A-9CC6-4BCCA8B38C14";
        // Unlike board-id and product-name, the MLB is stored without a trailing NUL.
        let mlb = Prop::Bytes(hw.mlb.as_bytes().to_vec());
        universal.insert(format!("{NVRAM_GUID}:ROM"), Prop::Bytes(hw.rom.clone()));
        universal.insert(format!("{NVRAM_GUID}:MLB"), mlb.clone());
        universal.insert("ROM".into(), Prop::Bytes(hw.rom.clone()));
        universal.insert("MLB".into(), mlb);
        universal.insert("IOMACAddress".into(), Prop::Bytes(hw.io_mac_address.to_vec()));
        universal.insert("UUID".into(), Prop::Str(hw.root_disk_uuid.clone()));

        let ethernet: HashMap<String, Prop> = [
            ("IOMACAddress".to_string(), Prop::Bytes(hw.io_mac_address.to_vec())),
        ].into_iter().collect();

        let mut io_classes = HashMap::new();
        io_classes.insert("IOPlatformExpertDevice".to_string(), platform.clone());
        io_classes.insert("IOService".to_string(), platform.clone());
        io_classes.insert("IOEthernetInterface".to_string(), ethernet);

        let mut registry = HashMap::new();
        registry.insert("IODeviceTree:/".to_string(), platform.clone());
        registry.insert("IOService:/".to_string(), platform.clone());

        let mut sysctl = HashMap::new();
        sysctl.insert("hw.model".into(), SysctlValue::Str(hw.product_name.clone()));
        sysctl.insert("kern.osversion".into(), SysctlValue::Str(hw.os_build_num.clone()));
        sysctl.insert("kern.ostype".into(), SysctlValue::Str("Darwin".into()));
        sysctl.insert("hw.machine".into(), SysctlValue::Str("x86_64".into()));
        sysctl.insert("kern.osrevision".into(), SysctlValue::Int(199506));
        sysctl.insert("hw.ncpu".into(), SysctlValue::Int(8));
        sysctl.insert("hw.cputype".into(), SysctlValue::Int(7));
        sysctl.insert("hw.cpu64bit_capable".into(), SysctlValue::Int(1));
        sysctl.insert("hw.memsize".into(), SysctlValue::Int(8 * 1024 * 1024 * 1024));
        sysctl.insert("hw.pagesize".into(), SysctlValue::Int(4096));

        Machine {
            heap_next: HEAP_BASE,
            sysctl,
            registry,
            universal,
            io_classes,
            cf_objects: HashMap::new(),
            io_objects: HashMap::new(),
            io_counter: 0,
            cf_counter: 0,
            stub_names: HashMap::new(),
            rng: 0x00A5_717E,
            root_device: "/dev/disk0s2".into(),
            fault: None,
            cfstring_range: (0, 0),
        }
    }

    fn next_rand(&mut self) -> u32 {
        // xorshift; the emulated code only needs unpredictability, not cryptographic quality —
        // NAC's own randomness is internal.
        let mut x = self.rng;
        x ^= x << 13; x ^= x >> 7; x ^= x << 17;
        self.rng = x;
        x as u32
    }
}

/// A Mach-O slice: just enough to map segments and resolve indirect-symbol import slots.
struct MachO<'a> {
    buf: &'a [u8],
    segments: Vec<Segment>,
    sections: HashMap<String, Section>,
    symtab: (u32, u32, u32, u32),
    indirect_off: u32,
}

struct Segment { vmaddr: u64, vmsize: u64, fileoff: u64, filesize: u64 }
#[derive(Clone)]
struct Section { addr: u64, size: u64, reserved1: u32 }

impl<'a> MachO<'a> {
    fn parse(buf: &'a [u8]) -> Result<Self, AbsintheError> {
        let rd32 = |o: usize| u32::from_le_bytes(buf[o..o + 4].try_into().unwrap());
        let rd64 = |o: usize| u64::from_le_bytes(buf[o..o + 8].try_into().unwrap());
        if rd32(0) != 0xFEED_FACF {
            return Err(AbsintheError::emu(format!(
                "bundled IMDAppleServices is not a 64-bit Mach-O (magic {:#010x}, want 0xfeedfacf)",
                rd32(0),
            )));
        }
        let ncmds = rd32(16);
        let mut off = 32usize;
        let mut segments = Vec::new();
        let mut sections = HashMap::new();
        let mut symtab = (0, 0, 0, 0);
        let mut indirect_off = 0;
        for _ in 0..ncmds {
            let cmd = rd32(off);
            let cmdsize = rd32(off + 4) as usize;
            match cmd {
                0x19 => {
                    let vmaddr = rd64(off + 24);
                    let vmsize = rd64(off + 32);
                    let fileoff = rd64(off + 40);
                    let filesize = rd64(off + 48);
                    segments.push(Segment { vmaddr, vmsize, fileoff, filesize });
                    let nsects = rd32(off + 64);
                    let mut so = off + 72;
                    for _ in 0..nsects {
                        let name = cstr16(&buf[so..so + 16]);
                        let addr = rd64(so + 32);
                        let size = rd64(so + 40);
                        let reserved1 = rd32(so + 68);
                        sections.insert(name, Section { addr, size, reserved1 });
                        so += 80;
                    }
                }
                0x2 => symtab = (rd32(off + 8), rd32(off + 12), rd32(off + 16), rd32(off + 20)),
                0xB => indirect_off = rd32(off + 8 + 4 * 12),
                _ => {}
            }
            off += cmdsize;
        }
        Ok(MachO { buf, segments, sections, symtab, indirect_off })
    }

    fn symbol_name(&self, index: u32) -> String {
        let (symoff, _n, stroff, _ss) = self.symtab;
        let rec = symoff as usize + index as usize * 16;
        let strx = u32::from_le_bytes(self.buf[rec..rec + 4].try_into().unwrap()) as usize;
        let start = stroff as usize + strx;
        let end = self.buf[start..].iter().position(|&b| b == 0).map(|p| start + p).unwrap_or(start);
        String::from_utf8_lossy(&self.buf[start..end]).into_owned()
    }

    /// Import slot address -> symbol name.
    fn import_slots(&self) -> HashMap<u64, String> {
        let mut out = HashMap::new();
        for name in ["__got", "__la_symbol_ptr", "__nl_symbol_ptr"] {
            if let Some(sec) = self.sections.get(name) {
                for i in 0..(sec.size / 8) {
                    let o = self.indirect_off as usize + (sec.reserved1 as usize + i as usize) * 4;
                    let idx = u32::from_le_bytes(self.buf[o..o + 4].try_into().unwrap());
                    if idx & 0xC000_0000 != 0 { continue; }
                    out.insert(sec.addr + i * 8, self.symbol_name(idx));
                }
            }
        }
        out
    }
}

fn cstr16(b: &[u8]) -> String {
    let end = b.iter().position(|&c| c == 0).unwrap_or(b.len());
    String::from_utf8_lossy(&b[..end]).into_owned()
}

/// The opaque handle the stub's `ValidationCtx` wraps. Owns a fully set-up emulator between the
/// three NAC calls: init produces the request and a native context, key-establishment folds in
/// Apple's reply, sign produces the validation data. The native context lives in emulator memory,
/// so the emulator must persist across all three.
pub struct Session {
    uc: Unicorn<'static, Machine>,
    stubs: HashMap<u64, String>,
    data_symbols: HashMap<String, u64>,
    text_range: (u64, u64),
    /// The native NACContext pointer returned by NACInit.
    ctx_ptr: u64,
}

// Entry points, recovered by disassembly (see nac-research/PHASE0.md). These are thin
// argument-checking wrappers that tail-jump into the obfuscated implementations.
const NAC_INIT: u64 = 0xB1DB0;
const NAC_KEY_ESTABLISHMENT: u64 = 0xB1DD0;
const NAC_SIGN: u64 = 0xB1DF0;

const DATA_SYMBOLS: &[&str] = &[
    "___stack_chk_guard", "_kIOMasterPortDefault", "_kCFAllocatorDefault",
    "_kCFBooleanTrue", "_kCFBooleanFalse", "_kCFTypeDictionaryKeyCallBacks",
    "_kCFTypeDictionaryValueCallBacks", "_kCFRunLoopDefaultMode", "__dispatch_main_q",
    "_kDADiskDescriptionVolumeUUIDKey", "_gGuidAppleX509CL", "_gGuidAppleX509TP",
    "_caSubjectInfoCommonNameKey",
];

impl Session {
    pub fn new(hardware: &HardwareConfig) -> Result<Self, AbsintheError> {
        let machine = Machine::from_hardware(hardware);
        let mut uc = Unicorn::new_with_data(Arch::X86, Mode::MODE_64, machine)
            .map_err(|e| AbsintheError::emu(format!("could not create the x86-64 Unicorn instance: {e:?}")))?;

        let macho = MachO::parse(IMD_APPLE_SERVICES)?;

        // Map segments at their native addresses; absolute pointers in __DATA stay valid.
        for seg in &macho.segments {
            if seg.vmsize == 0 { continue; }
            let start = align_down(seg.vmaddr);
            let size = align_up(seg.vmaddr + seg.vmsize) - start;
            uc.mem_map(start, size, Prot::ALL)
                .map_err(|e| AbsintheError::emu(format!("mapping binary segment at {start:#x} (+{size:#x}): {e:?}")))?;
            if seg.filesize > 0 {
                let data = &IMD_APPLE_SERVICES[seg.fileoff as usize..(seg.fileoff + seg.filesize) as usize];
                uc.mem_write(seg.vmaddr, data)
                    .map_err(|e| AbsintheError::emu(format!("writing binary segment at {:#x}: {e:?}", seg.vmaddr)))?;
            }
        }
        for (base, size) in [(STACK_BASE, STACK_SIZE), (HEAP_BASE, HEAP_SIZE),
                             (STUB_BASE, STUB_SIZE), (XDATA_BASE, XDATA_SIZE),
                             (RETURN_MAGIC, PAGE)] {
            uc.mem_map(base, size, Prot::ALL)
                .map_err(|e| AbsintheError::emu(format!("mapping scratch region at {base:#x}: {e:?}")))?;
        }

        // Data symbols: the slot holds the address of a variable cell.
        let mut data_symbols = HashMap::new();
        let mut cursor = XDATA_BASE;
        for &name in DATA_SYMBOLS {
            let value: u64 = match name {
                "___stack_chk_guard" => 0xDEAD_BEEF_CAFE_F00D,
                "_kCFBooleanTrue" => { let m = uc.get_data_mut(); make_cf(m, CfValue::Bool(true)) }
                "_kCFBooleanFalse" => { let m = uc.get_data_mut(); make_cf(m, CfValue::Bool(false)) }
                "_kDADiskDescriptionVolumeUUIDKey" => {
                    let m = uc.get_data_mut(); make_cf(m, CfValue::Str("DAVolumeUUID".into()))
                }
                _ => 0,
            };
            uc.mem_write(cursor, &value.to_le_bytes())
                .map_err(|e| AbsintheError::emu(format!("initialising data symbol {name} at {cursor:#x}: {e:?}")))?;
            data_symbols.insert(name.to_string(), cursor);
            cursor += 16;
        }

        // Function imports: each unique symbol gets a stub address holding a lone `ret`, so an
        // unhooked import returns cleanly; the code hook below intercepts them all.
        let mut stubs = HashMap::new();
        let mut name_to_stub: HashMap<String, u64> = HashMap::new();
        let mut next_stub = STUB_BASE;
        for (slot, name) in macho.import_slots() {
            if let Some(&cell) = data_symbols.get(&name) {
                uc.mem_write(slot, &cell.to_le_bytes())
                    .map_err(|e| AbsintheError::emu(format!("binding data import {name} at {slot:#x}: {e:?}")))?;
                continue;
            }
            let stub = *name_to_stub.entry(name.clone()).or_insert_with(|| {
                let s = next_stub;
                next_stub += 0x10;
                s
            });
            if stubs.insert(stub, name.clone()).is_none() {
                uc.mem_write(stub, &[0xC3]).ok();  // ret
            }
            uc.mem_write(slot, &stub.to_le_bytes())
                .map_err(|e| AbsintheError::emu(format!("binding import stub {name} at {slot:#x}: {e:?}")))?;
        }
        uc.get_data_mut().stub_names = stubs.clone();

        let text = macho.sections.get("__text")
            .ok_or_else(|| AbsintheError::emu("bundled IMDAppleServices has no __text section"))?;
        let text_range = (text.addr, text.addr + text.size);
        if let Some(cfs) = macho.sections.get("__cfstring") {
            uc.get_data_mut().cfstring_range = (cfs.addr, cfs.addr + cfs.size);
        }

        uc.add_code_hook(STUB_BASE, STUB_BASE + STUB_SIZE, on_stub)
            .map_err(|e| AbsintheError::emu(format!("installing the import-stub hook: {e:?}")))?;
        uc.add_mem_hook(HookType::MEM_INVALID, 0, u64::MAX, on_bad_mem)
            .map_err(|e| AbsintheError::emu(format!("installing the invalid-memory hook: {e:?}")))?;

        Ok(Session { uc, stubs, data_symbols, text_range, ctx_ptr: 0 })
    }

    fn heap_alloc(&mut self, size: u64, data: &[u8]) -> u64 {
        let m = self.uc.get_data_mut();
        let addr = m.heap_next;
        m.heap_next = (m.heap_next + size.max(1) + 0x1F) & !0xF;
        if !data.is_empty() {
            self.uc.mem_write(addr, data).ok();
        } else {
            self.uc.mem_write(addr, &vec![0u8; size as usize]).ok();
        }
        addr
    }

    fn call(&mut self, func: u64, args: &[u64]) -> Result<u32, AbsintheError> {
        let rsp = STACK_BASE + STACK_SIZE - 0x1000;
        self.uc.mem_write(rsp, &RETURN_MAGIC.to_le_bytes()).ok();
        self.uc.reg_write(RegisterX86::RSP, rsp).ok();
        self.uc.reg_write(RegisterX86::RBP, rsp).ok();
        let regs = [RegisterX86::RDI, RegisterX86::RSI, RegisterX86::RDX,
                    RegisterX86::RCX, RegisterX86::R8, RegisterX86::R9];
        for (r, &v) in regs.iter().zip(args) {
            self.uc.reg_write(*r, v).ok();
        }
        self.uc.get_data_mut().fault = None;
        self.uc.emu_start(func, RETURN_MAGIC, 0, 0).map_err(|e| {
            let pc = self.uc.reg_read(RegisterX86::RIP).unwrap_or(0);
            AbsintheError::emu(format!("emulation of Apple code at entry {func:#x} aborted: {e:?} (rip {pc:#x})"))
        })?;
        if let Some(f) = self.uc.get_data().fault.clone() {
            return Err(AbsintheError::emu(format!("fault while emulating Apple code at entry {func:#x}: {f}")));
        }
        Ok((self.uc.reg_read(RegisterX86::RAX).unwrap_or(0) & 0xFFFF_FFFF) as u32)
    }

    fn read_u64(&self, addr: u64) -> u64 {
        let mut b = [0u8; 8];
        self.uc.mem_read(addr, &mut b).ok();
        u64::from_le_bytes(b)
    }
    fn read_u32(&self, addr: u64) -> u32 {
        let mut b = [0u8; 4];
        self.uc.mem_read(addr, &mut b).ok();
        u32::from_le_bytes(b)
    }
    fn read_bytes(&self, addr: u64, len: u64) -> Vec<u8> {
        let mut v = vec![0u8; len as usize];
        self.uc.mem_read(addr, &mut v).ok();
        v
    }

    /// NACInit: certificate in, opening request + native context out.
    /// Signature (beeper/mac-registration-provider): (cert, len, &ctx, &reqPtr, &reqLen).
    pub fn init(&mut self, cert: &[u8], out_request: &mut Vec<u8>) -> Result<(), AbsintheError> {
        let cert_ptr = self.heap_alloc(cert.len() as u64, cert);
        let out_ctx = self.heap_alloc(8, &[]);
        let out_req = self.heap_alloc(8, &[]);
        let out_len = self.heap_alloc(4, &[]);
        let rc = self.call(NAC_INIT, &[cert_ptr, cert.len() as u64, out_ctx, out_req, out_len])?;
        if rc != 0 {
            return Err(AbsintheError::emu(format!("NACInit returned Apple error code {}", rc as i32)));
        }
        self.ctx_ptr = self.read_u64(out_ctx);
        let req_ptr = self.read_u64(out_req);
        let req_len = self.read_u32(out_len) as u64;
        *out_request = self.read_bytes(req_ptr, req_len);
        Ok(())
    }

    /// NACKeyEstablishment: fold Apple's session-info reply into the context.
    pub fn key_establishment(&mut self, response: &[u8]) -> Result<(), AbsintheError> {
        let resp_ptr = self.heap_alloc(response.len() as u64, response);
        let rc = self.call(NAC_KEY_ESTABLISHMENT, &[self.ctx_ptr, resp_ptr, response.len() as u64])?;
        if rc != 0 { return Err(AbsintheError::emu(format!("NACKeyEstablishment returned Apple error code {}", rc as i32))); }
        Ok(())
    }

    /// NACSign: produce the validation data blob.
    /// Signature: (ctx, null, 0, &outPtr, &outLen).
    pub fn sign(&mut self) -> Result<Vec<u8>, AbsintheError> {
        let out_val = self.heap_alloc(8, &[]);
        let out_len = self.heap_alloc(4, &[]);
        let rc = self.call(NAC_SIGN, &[self.ctx_ptr, 0, 0, out_val, out_len])?;
        if rc != 0 { return Err(AbsintheError::emu(format!("NACSign returned Apple error code {}", rc as i32))); }
        let ptr = self.read_u64(out_val);
        let len = self.read_u32(out_len) as u64;
        Ok(self.read_bytes(ptr, len))
    }
}

// -- CoreFoundation object bookkeeping ---------------------------------------------

fn make_cf(m: &mut Machine, value: CfValue) -> u64 {
    m.cf_counter += 1;
    let addr = 0x5_0000_0000 + m.cf_counter * 0x20;
    m.cf_objects.insert(addr, value);
    addr
}

// -- the import hook: this is where the emulated code re-enters Rust --------------

fn on_bad_mem(uc: &mut Unicorn<Machine>, _t: MemType, address: u64, _size: usize, _v: i64) -> bool {
    uc.get_data_mut().fault = Some(format!("bad mem access at {address:#x}"));
    false
}

fn read_cstring(uc: &Unicorn<Machine>, addr: u64) -> String {
    let mut out = Vec::new();
    for i in 0..256u64 {
        let mut b = [0u8; 1];
        if uc.mem_read(addr + i, &mut b).is_err() || b[0] == 0 { break; }
        out.push(b[0]);
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn cf_value(m: &Machine, uc: &Unicorn<Machine>, addr: u64) -> Option<CfValue> {
    if let Some(v) = m.cf_objects.get(&addr) {
        return Some(v.clone());
    }
    // Constant CFStrings baked into __cfstring: struct is { isa, flags, char* ptr, length }.
    let (lo, hi) = m.cfstring_range;
    if addr >= lo && addr < hi {
        let mut rec = [0u8; 32];
        uc.mem_read(addr, &mut rec).ok()?;
        let ptr = u64::from_le_bytes(rec[16..24].try_into().unwrap());
        let len = u64::from_le_bytes(rec[24..32].try_into().unwrap());
        let mut bytes = vec![0u8; len as usize];
        uc.mem_read(ptr, &mut bytes).ok()?;
        return Some(CfValue::Str(String::from_utf8_lossy(&bytes).into_owned()));
    }
    None
}

fn on_stub(uc: &mut Unicorn<Machine>, address: u64, _size: u32) {
    let name = match uc.get_data().stub_names.get(&(address & !0xF)) {
        Some(n) => n.clone(),
        None => return,
    };
    let rsp = uc.reg_read(RegisterX86::RSP).unwrap_or(0);
    let mut ret = [0u8; 8];
    uc.mem_read(rsp, &mut ret).ok();
    let ret_addr = u64::from_le_bytes(ret);
    let a = [
        uc.reg_read(RegisterX86::RDI).unwrap_or(0),
        uc.reg_read(RegisterX86::RSI).unwrap_or(0),
        uc.reg_read(RegisterX86::RDX).unwrap_or(0),
        uc.reg_read(RegisterX86::RCX).unwrap_or(0),
        uc.reg_read(RegisterX86::R8).unwrap_or(0),
        uc.reg_read(RegisterX86::R9).unwrap_or(0),
    ];

    let result = dispatch(uc, &name, &a);

    uc.reg_write(RegisterX86::RAX, result).ok();
    uc.reg_write(RegisterX86::RSP, rsp + 8).ok();
    uc.reg_write(RegisterX86::RIP, ret_addr).ok();
}

/// Allocate on the emulated heap from within a hook.
fn hook_alloc(uc: &mut Unicorn<Machine>, size: u64) -> u64 {
    let m = uc.get_data_mut();
    let addr = m.heap_next;
    m.heap_next = (m.heap_next + size.max(1) + 0x1F) & !0xF;
    let zeros = vec![0u8; size.min(1 << 20) as usize];
    uc.mem_write(addr, &zeros).ok();
    addr
}

/// Whether `var` is set, looked up once. Comparing the emulator's behaviour against the reference
/// implementation means diffing hundreds of calls per run, so the check has to be free.
fn tracing(var: &'static str, cell: &'static std::sync::OnceLock<bool>) -> bool {
    *cell.get_or_init(|| std::env::var_os(var).is_some())
}

fn dispatch(uc: &mut Unicorn<Machine>, name: &str, a: &[u64; 6]) -> u64 {
    static TRACE_CALLS: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    if tracing("ABSINTHE_TRACE_CALLS", &TRACE_CALLS) {
        eprintln!("[absinthe] call {name}");
    }
    match name {
        "_malloc" | "_calloc" => {
            let size = if name == "_calloc" { a[0] * a[1] } else { a[0] };
            hook_alloc(uc, size)
        }
        "_malloc_zone_malloc" => hook_alloc(uc, a[1]),
        "_realloc" => {
            let n = hook_alloc(uc, a[1]);
            if a[0] != 0 {
                let data = { let mut v = vec![0u8; a[1] as usize]; uc.mem_read(a[0], &mut v).ok(); v };
                uc.mem_write(n, &data).ok();
            }
            n
        }
        "_free" | "_malloc_zone_free" | "_CFRelease" | "_IOObjectRelease"
        | "_dispatch_once" | "_CFRetain" | "_CFMakeCollectable" => {
            if name == "_CFRetain" || name == "_CFMakeCollectable" { a[0] } else { 0 }
        }
        "_memcpy" | "_memmove" | "___memcpy_chk" | "___memmove_chk" => {
            if a[2] != 0 {
                let data = { let mut v = vec![0u8; a[2] as usize]; uc.mem_read(a[1], &mut v).ok(); v };
                uc.mem_write(a[0], &data).ok();
            }
            a[0]
        }
        "_memset" | "___memset_chk" => {
            if a[2] != 0 { uc.mem_write(a[0], &vec![(a[1] & 0xFF) as u8; a[2] as usize]).ok(); }
            a[0]
        }
        "_bzero" | "___bzero" => {
            if a[1] != 0 { uc.mem_write(a[0], &vec![0u8; a[1] as usize]).ok(); }
            a[0]
        }
        "_arc4random" => uc.get_data_mut().next_rand() as u64,
        "_pthread_self" => 0xE100_0001,
        "_gettimeofday" => {
            if a[0] != 0 {
                let mut buf = [0u8; 16];
                buf[..8].copy_from_slice(&1_600_000_000i64.to_le_bytes());
                uc.mem_write(a[0], &buf).ok();
            }
            0
        }
        "_sysctlbyname" => sysctlbyname(uc, a),
        "_statfs$INODE64" => statfs(uc, a),
        "_IORegistryEntryFromPath" => io_from_path(uc, a),
        "_IOServiceMatching" => {
            let cls = read_cstring(uc, a[0]);
            let m = uc.get_data_mut();
            let mut d = HashMap::new();
            d.insert("IOProviderClass".to_string(), 0u64);
            let _ = d;
            // store class name as a CF dict carrying the provider class string
            let mut dict = HashMap::new();
            let key = make_cf(m, CfValue::Str("IOProviderClass".into()));
            let val = make_cf(m, CfValue::Str(cls));
            dict.insert("IOProviderClass".to_string(), val);
            let _ = key;
            make_cf(uc.get_data_mut(), CfValue::Dict(dict))
        }
        "_IOServiceGetMatchingService" => io_matching(uc, a, false),
        "_IOServiceGetMatchingServices" => io_matching(uc, a, true),
        "_IOIteratorNext" => io_iter_next(uc, a),
        "_IORegistryEntryGetParentEntry" => io_parent(uc, a),
        "_IORegistryEntryCreateCFProperty" => io_create_prop(uc, a),
        "_CFGetTypeID" => cf_type_id(uc, a),
        "_CFStringGetTypeID" => 7,
        "_CFDataGetTypeID" => 19,
        "_CFDataGetLength" => cf_data_len(uc, a),
        "_CFDataGetBytes" => cf_data_bytes(uc, a),
        "_CFStringGetLength" => cf_str_len(uc, a),
        // Apple's code sizes a buffer with this and then treats that size as the length of the
        // field it embeds, so returning CoreFoundation's true worst case (4n+1) inflates the
        // validation data — 773 bytes instead of 517 for a three-string identity. The reference
        // returns the length itself, which is what reproduces genuine output.
        "_CFStringGetMaximumSizeForEncoding" => a[0],
        "_CFStringGetCString" => cf_str_cstring(uc, a),
        "_CFDictionaryCreateMutable" => make_cf(uc.get_data_mut(), CfValue::Dict(HashMap::new())),
        "_CFDictionarySetValue" => cf_dict_set(uc, a),
        "_CFDictionaryGetValue" => cf_dict_get(uc, a),
        "_DASessionCreate" => make_cf(uc.get_data_mut(), CfValue::Da),
        "_DADiskCreateFromBSDName" => {
            let n = read_cstring(uc, a[2]);
            make_cf(uc.get_data_mut(), CfValue::DaDisk(n))
        }
        "_DADiskCopyDescription" => {
            let uuid = uc.get_data().registry.get("IODeviceTree:/")
                .and_then(|_| None::<String>)
                .unwrap_or_default();
            let _ = uuid;
            let root_uuid = universal_uuid(uc);
            let m = uc.get_data_mut();
            let val = make_cf(m, CfValue::Str(root_uuid));
            let mut dict = HashMap::new();
            dict.insert("DAVolumeUUID".to_string(), val);
            make_cf(uc.get_data_mut(), CfValue::Dict(dict))
        }
        "_CFUUIDCreateString" => {
            let v = cf_value(uc.get_data(), uc, a[1]);
            let s = match v { Some(CfValue::Str(s)) => s, _ => universal_uuid(uc) };
            make_cf(uc.get_data_mut(), CfValue::Str(s))
        }
        "___stack_chk_fail" => {
            uc.get_data_mut().fault = Some("stack check failed".into());
            0
        }
        // Notification/dispatch/logging calls the NAC path does not depend on: no-op.
        _ => 0,
    }
}

fn universal_uuid(uc: &Unicorn<Machine>) -> String {
    match uc.get_data().universal.get("UUID") {
        Some(Prop::Str(s)) => s.clone(),
        _ => String::new(),
    }
}

fn sysctlbyname(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let name = read_cstring(uc, a[0]);
    let (oldp, oldlenp) = (a[1], a[2]);
    let value = uc.get_data().sysctl.get(&name).cloned();
    let bytes = match value {
        None => return 0xFFFF_FFFF,
        Some(SysctlValue::Str(s)) => { let mut v = s.into_bytes(); v.push(0); v }
        Some(SysctlValue::Int(n)) => {
            let want = if oldlenp != 0 {
                let mut b = [0u8; 8]; uc.mem_read(oldlenp, &mut b).ok(); u64::from_le_bytes(b)
            } else { 4 };
            if want >= 8 { n.to_le_bytes().to_vec() } else { (n as u32).to_le_bytes().to_vec() }
        }
    };
    if oldlenp != 0 {
        let cap = { let mut b = [0u8; 8]; uc.mem_read(oldlenp, &mut b).ok(); u64::from_le_bytes(b) };
        uc.mem_write(oldlenp, &(bytes.len() as u64).to_le_bytes()).ok();
        if oldp != 0 && cap >= bytes.len() as u64 { uc.mem_write(oldp, &bytes).ok(); }
    } else if oldp != 0 {
        uc.mem_write(oldp, &bytes).ok();
    }
    0
}

fn statfs(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    if a[1] == 0 { return 0xFFFF_FFFF; }
    let dev = uc.get_data().root_device.clone();
    uc.mem_write(a[1], &vec![0u8; 2168]).ok();
    uc.mem_write(a[1] + 72, b"hfs\0").ok();
    uc.mem_write(a[1] + 88, b"/\0").ok();
    let mut d = dev.into_bytes(); d.push(0);
    uc.mem_write(a[1] + 1112, &d).ok();
    0
}

fn new_io_object(m: &mut Machine, obj: IoObject) -> u64 {
    m.io_counter += 1;
    let handle = 0xE000_0000 + m.io_counter;
    m.io_objects.insert(handle, obj);
    handle
}

fn io_from_path(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let path = read_cstring(uc, a[1]);
    let m = uc.get_data_mut();
    let props = m.registry.get(&path).cloned().unwrap_or_else(|| m.universal.clone());
    new_io_object(uc.get_data_mut(), IoObject::Props(props))
}

fn io_matching(uc: &mut Unicorn<Machine>, a: &[u64; 6], plural: bool) -> u64 {
    let cls = match cf_value(uc.get_data(), uc, a[1]) {
        Some(CfValue::Dict(d)) => d.get("IOProviderClass")
            .and_then(|&h| match uc.get_data().cf_objects.get(&h) {
                Some(CfValue::Str(s)) => Some(s.clone()), _ => None })
            .unwrap_or_default(),
        _ => String::new(),
    };
    // An unmatched class must still yield a usable service. The reference implementation returns a
    // fixed handle for *any* class and serves its properties from the flat identity table, so
    // returning NULL here would drop whichever identifier the code was about to read.
    let props = uc.get_data().io_classes.get(&cls).cloned()
        .unwrap_or_else(|| uc.get_data().universal.clone());
    if plural {
        let it = new_io_object(uc.get_data_mut(), IoObject::Iter { entries: vec![props], pos: 0 });
        uc.mem_write(a[2], &(it as u32).to_le_bytes()).ok();
        0
    } else {
        new_io_object(uc.get_data_mut(), IoObject::Props(props))
    }
}

fn io_iter_next(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let next = {
        let m = uc.get_data_mut();
        match m.io_objects.get_mut(&a[0]) {
            Some(IoObject::Iter { entries, pos }) if *pos < entries.len() => {
                let e = entries[*pos].clone();
                *pos += 1;
                Some(e)
            }
            _ => None,
        }
    };
    match next {
        Some(props) => new_io_object(uc.get_data_mut(), IoObject::Props(props)),
        None => 0,
    }
}

fn io_parent(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let props = uc.get_data().universal.clone();
    let parent = new_io_object(uc.get_data_mut(), IoObject::Props(props));
    uc.mem_write(a[2], &(parent as u32).to_le_bytes()).ok();
    0
}

fn io_create_prop(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let key = match cf_value(uc.get_data(), uc, a[1]) {
        Some(CfValue::Str(s)) => s,
        _ => return 0,
    };
    let props_val = {
        let m = uc.get_data();
        let own = match m.io_objects.get(&a[0]) {
            Some(IoObject::Props(p)) => p.get(&key).cloned(),
            _ => None,
        };
        // Apple's code does not always read a property from the entry that actually carries it —
        // it walks to a parent, or opens IODeviceTree:/ and asks for an NVRAM variable. The
        // reference implementation serves every identity key from one flat table regardless of
        // which entry was opened, so fall back to that rather than returning NULL and silently
        // dropping the identifier from the validation data.
        own.or_else(|| m.universal.get(&key).cloned())
    };
    static TRACE_KEYS: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    if tracing("ABSINTHE_TRACE_KEYS", &TRACE_KEYS) {
        eprintln!("[absinthe] IORegistry {key} -> {}", match &props_val {
            Some(Prop::Str(s)) => format!("Str({s})"),
            Some(Prop::CStr(b)) => format!("CStr({} bytes)", b.len()),
            Some(Prop::Bytes(b)) => format!("Data({} bytes)", b.len()),
            None => "NULL".to_string(),
        });
    }
    match props_val {
        Some(Prop::Str(s)) => make_cf(uc.get_data_mut(), CfValue::Str(s)),
        Some(Prop::CStr(b)) | Some(Prop::Bytes(b)) => {
            // board-id/model are stored as C strings but read back as CFData by the code; both are
            // exposed as CFData here, matching what the caller does with the bytes.
            make_cf(uc.get_data_mut(), CfValue::Data(b))
        }
        None => 0,
    }
}

fn cf_type_id(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    match cf_value(uc.get_data(), uc, a[0]) {
        Some(CfValue::Str(_)) => 7,
        Some(CfValue::Data(_)) => 19,
        Some(CfValue::Dict(_)) => 18,
        _ => 0,
    }
}

fn cf_data_len(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    match cf_value(uc.get_data(), uc, a[0]) {
        Some(CfValue::Data(d)) => d.len() as u64,
        _ => 0,
    }
}

fn cf_data_bytes(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    // CFDataGetBytes(data, CFRange{loc,len}, buffer): range passed in rsi(loc), rdx(len), buf rcx.
    let (loc, len, buf) = (a[1], a[2], a[3]);
    if let Some(CfValue::Data(d)) = cf_value(uc.get_data(), uc, a[0]) {
        let end = ((loc + len) as usize).min(d.len());
        let start = (loc as usize).min(end);
        if buf != 0 && end > start { uc.mem_write(buf, &d[start..end]).ok(); }
    }
    0
}

fn cf_str_len(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    match cf_value(uc.get_data(), uc, a[0]) {
        Some(CfValue::Str(s)) => s.chars().count() as u64,
        _ => 0,
    }
}

fn cf_str_cstring(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let (buf, size) = (a[1], a[2]);
    if let Some(CfValue::Str(s)) = cf_value(uc.get_data(), uc, a[0]) {
        let raw = s.into_bytes();
        if raw.len() as u64 <= size {
            uc.mem_write(buf, &raw).ok();
            // The buffer came from the zero-filling allocator, so it is already terminated; only
            // write the NUL where it genuinely fits. Demanding room for it would fail the call
            // outright for a buffer sized to the string length, which is what the caller asks for.
            if (raw.len() as u64) < size {
                uc.mem_write(buf + raw.len() as u64, &[0u8]).ok();
            }
            return 1;
        }
    }
    0
}

fn cf_dict_set(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let key = match cf_value(uc.get_data(), uc, a[1]) {
        Some(CfValue::Str(s)) => s,
        _ => return 0,
    };
    let m = uc.get_data_mut();
    if let Some(CfValue::Dict(d)) = m.cf_objects.get_mut(&a[0]) {
        d.insert(key, a[2]);
    }
    0
}

fn cf_dict_get(uc: &mut Unicorn<Machine>, a: &[u64; 6]) -> u64 {
    let key = match cf_value(uc.get_data(), uc, a[1]) {
        Some(CfValue::Str(s)) => s,
        _ => return 0,
    };
    match uc.get_data().cf_objects.get(&a[0]) {
        Some(CfValue::Dict(d)) => d.get(&key).copied().unwrap_or(0),
        _ => 0,
    }
}
