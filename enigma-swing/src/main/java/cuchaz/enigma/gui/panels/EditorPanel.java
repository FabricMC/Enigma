package cuchaz.enigma.gui.panels;

import java.awt.AWTKeyStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSeparator;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import javax.swing.text.Highlighter.HighlightPainter;

import de.sciss.syntaxpane.DefaultSyntaxKit;
import de.sciss.syntaxpane.SyntaxDocument;
import de.sciss.syntaxpane.actions.ActionUtils;
import org.jetbrains.annotations.Nullable;

import cuchaz.enigma.EnigmaProject;
import cuchaz.enigma.analysis.EntryReference;
import cuchaz.enigma.api.service.GuiService;
import cuchaz.enigma.classhandle.ClassHandle;
import cuchaz.enigma.classhandle.ClassHandleError;
import cuchaz.enigma.events.ClassHandleListener;
import cuchaz.enigma.gui.BrowserCaret;
import cuchaz.enigma.gui.EditableType;
import cuchaz.enigma.gui.Gui;
import cuchaz.enigma.gui.GuiController;
import cuchaz.enigma.gui.config.LookAndFeel;
import cuchaz.enigma.gui.config.Themes;
import cuchaz.enigma.gui.config.UiConfig;
import cuchaz.enigma.gui.elements.EditorPopupMenu;
import cuchaz.enigma.gui.elements.GutterIcon;
import cuchaz.enigma.gui.events.EditorActionListener;
import cuchaz.enigma.gui.events.ThemeChangeListener;
import cuchaz.enigma.gui.highlight.BoxHighlightPainter;
import cuchaz.enigma.gui.highlight.SelectionHighlightPainter;
import cuchaz.enigma.gui.util.EnigmaIconImpl;
import cuchaz.enigma.gui.util.GridBagConstraintsBuilder;
import cuchaz.enigma.gui.util.ScaleUtil;
import cuchaz.enigma.source.DecompiledClassSource;
import cuchaz.enigma.source.RenamableTokenType;
import cuchaz.enigma.source.SourceIndex;
import cuchaz.enigma.source.Token;
import cuchaz.enigma.translation.mapping.EntryRemapper;
import cuchaz.enigma.translation.mapping.EntryResolver;
import cuchaz.enigma.translation.mapping.ResolutionStrategy;
import cuchaz.enigma.translation.representation.entry.ClassEntry;
import cuchaz.enigma.translation.representation.entry.Entry;
import cuchaz.enigma.translation.representation.entry.LocalVariableEntry;
import cuchaz.enigma.utils.I18n;
import cuchaz.enigma.utils.Pair;
import cuchaz.enigma.utils.Result;

public class EditorPanel {
	private final JPanel ui = new JPanel();
	private final JEditorPane editor = new JEditorPane();
	private final JScrollPane editorScrollPane = new JScrollPane(this.editor);
	private final GutterPanel gutterPanel;
	private final EditorPopupMenu popupMenu;

	// progress UI
	private final JLabel decompilingLabel = new JLabel(I18n.translate("editor.decompiling"), JLabel.CENTER);
	private final JProgressBar decompilingProgressBar = new JProgressBar(0, 100);

	// error display UI
	private final JLabel errorLabel = new JLabel();
	private final JTextArea errorTextArea = new JTextArea();
	private final JScrollPane errorScrollPane = new JScrollPane(this.errorTextArea);
	private final JButton retryButton = new JButton(I18n.translate("prompt.retry"));

	private DisplayMode mode = DisplayMode.INACTIVE;

	private final GuiController controller;
	private final Gui gui;

	private EntryReference<Entry<?>, Entry<?>> cursorReference;
	private EntryReference<Entry<?>, Entry<?>> nextReference;
	private boolean mouseIsPressed = false;
	private boolean shouldNavigateOnClick;

	public LookAndFeel editorLaf;
	private int fontSize = 12;
	private Map<RenamableTokenType, BoxHighlightPainter> boxHighlightPainters;

	private final List<EditorActionListener> listeners = new ArrayList<>();

	private final ThemeChangeListener themeChangeListener;

	private ClassHandle classHandle;
	private DecompiledClassSource source;
	private boolean settingSource;

	public EditorPanel(Gui gui) {
		this.gui = gui;
		this.controller = gui.getController();

		customizeEditor(this.editor);
		this.editor.addCaretListener(event -> onCaretMove(event.getDot(), this.mouseIsPressed));

		// Remove the tab key from focus traversal keys (we give it a different meaning)
		Set<AWTKeyStroke> focusTraversalKeys = new HashSet<>(this.editor.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS));
		focusTraversalKeys.removeIf(key -> key.getKeyCode() == KeyEvent.VK_TAB);
		this.editor.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, focusTraversalKeys);

		// set unit increment to height of one line, the amount scrolled per
		// mouse wheel rotation is then controlled by OS settings
		this.editorScrollPane.getVerticalScrollBar().setUnitIncrement(this.editor.getFontMetrics(this.editor.getFont()).getHeight());

		this.gutterPanel = new GutterPanel(this.editor, (JComponent) this.editorScrollPane.getRowHeader().getView());
		this.editorScrollPane.setRowHeaderView(this.gutterPanel);

		// init editor popup menu
		this.popupMenu = new EditorPopupMenu(this, gui);
		this.editor.setComponentPopupMenu(this.popupMenu.getUi());

		this.decompilingLabel.setFont(ScaleUtil.getFont(this.decompilingLabel.getFont().getFontName(), Font.BOLD, 26));
		this.decompilingProgressBar.setIndeterminate(true);
		this.errorTextArea.setEditable(false);
		this.errorTextArea.setFont(ScaleUtil.getFont(Font.MONOSPACED, Font.PLAIN, 10));

		this.boxHighlightPainters = Themes.getBoxHighlightPainters();

		this.editor.addMouseListener(new MouseAdapter() {
			@Override
			public void mousePressed(MouseEvent mouseEvent) {
				EditorPanel.this.mouseIsPressed = true;
			}

			@Override
			public void mouseReleased(MouseEvent e) {
				switch (e.getButton()) {
				case MouseEvent.BUTTON3: // Right click
					EditorPanel.this.editor.setCaretPosition(EditorPanel.this.editor.viewToModel(e.getPoint()));
					break;

				case 4: // Back navigation
					gui.getController().openPreviousReference();
					break;

				case 5: // Forward navigation
					gui.getController().openNextReference();
					break;
				}

				EditorPanel.this.mouseIsPressed = false;
			}
		});
		this.editor.addKeyListener(new KeyAdapter() {
			@Override
			public void keyPressed(KeyEvent event) {
				if (event.isControlDown()) {
					EditorPanel.this.shouldNavigateOnClick = false;

					if (EditorPanel.this.popupMenu.handleKeyEvent(event)) {
						return;
					}

					switch (event.getKeyCode()) {
					case KeyEvent.VK_F5:
						if (EditorPanel.this.classHandle != null) {
							EditorPanel.this.classHandle.invalidate();
						}

						break;

					case KeyEvent.VK_F:
						// prevent navigating on click when quick find activated
						break;

					case KeyEvent.VK_ADD:
					case KeyEvent.VK_EQUALS:
					case KeyEvent.VK_PLUS:
						offsetEditorZoom(2);
						break;
					case KeyEvent.VK_SUBTRACT:
					case KeyEvent.VK_MINUS:
						offsetEditorZoom(-2);
						break;

					default:
						EditorPanel.this.shouldNavigateOnClick = true; // CTRL
						break;
					}
				} else if (event.getKeyCode() == KeyEvent.VK_TAB) {
					EditorPanel.this.navigateToNextObfuscatedToken();
					event.consume();
				}
			}

			@Override
			public void keyTyped(KeyEvent event) {
				EntryReference<Entry<?>, Entry<?>> ref = EditorPanel.this.getCursorReference();

				if (ref == null) {
					return;
				}

				if (!EditorPanel.this.controller.project.isRenamable(ref)) {
					return;
				}

				if (!event.isControlDown() && !event.isAltDown() && Character.isJavaIdentifierPart(event.getKeyChar())) {
					EnigmaProject project = gui.getController().project;
					EntryReference<Entry<?>, Entry<?>> reference = project.getMapper().deobfuscate(EditorPanel.this.cursorReference);
					Entry<?> entry = reference.getNameableEntry();

					String name = String.valueOf(event.getKeyChar());

					if (entry instanceof ClassEntry && ((ClassEntry) entry).getParent() == null) {
						String packageName = ((ClassEntry) entry).getPackageName();

						if (packageName != null) {
							name = packageName + "/" + name;
						}
					}

					gui.startRename(EditorPanel.this, name);
				}
			}

			@Override
			public void keyReleased(KeyEvent event) {
				EditorPanel.this.shouldNavigateOnClick = event.isControlDown();
			}
		});

		this.retryButton.addActionListener(_e -> redecompileClass());

		this.themeChangeListener = (laf, boxHighlightPainters) -> {
			if ((this.editorLaf == null || this.editorLaf != laf)) {
				this.editor.updateUI();
				this.editor.setBackground(UiConfig.getEditorBackgroundColor());

				if (this.editorLaf != null) {
					this.classHandle.invalidateMapped();
				}

				this.editorLaf = laf;
			}

			this.boxHighlightPainters = boxHighlightPainters;
		};

		this.ui.putClientProperty(EditorPanel.class, this);
	}

	public static void customizeEditor(JEditorPane editor) {
		editor.setEditable(false);
		editor.setSelectionColor(new Color(31, 46, 90));
		editor.setCaret(new BrowserCaret());
		editor.setCaretColor(UiConfig.getCaretColor());
		editor.setContentType("text/enigma-sources");
		editor.setBackground(UiConfig.getEditorBackgroundColor());
		DefaultSyntaxKit kit = (DefaultSyntaxKit) editor.getEditorKit();
		kit.toggleComponent(editor, "de.sciss.syntaxpane.components.TokenMarker");
	}

	@Nullable
	public static EditorPanel byUi(Component ui) {
		if (ui instanceof JComponent) {
			Object prop = ((JComponent) ui).getClientProperty(EditorPanel.class);

			if (prop instanceof EditorPanel) {
				return (EditorPanel) prop;
			}
		}

		return null;
	}

	public void setClassHandle(ClassHandle handle) {
		ClassEntry old = null;

		if (this.classHandle != null) {
			old = this.classHandle.getRef();
			this.classHandle.close();
		}

		setClassHandle0(old, handle);
	}

	private void setClassHandle0(ClassEntry old, ClassHandle handle) {
		this.setDisplayMode(DisplayMode.IN_PROGRESS);
		setCursorReference(null);

		handle.addListener(new ClassHandleListener() {
			@Override
			public void onDeobfRefChanged(ClassHandle h, ClassEntry deobfRef) {
				SwingUtilities.invokeLater(() -> {
					EditorPanel.this.listeners.forEach(l -> l.onTitleChanged(EditorPanel.this, getFileName()));
				});
			}

			@Override
			public void onMappedSourceChanged(ClassHandle h, Result<DecompiledClassSource, ClassHandleError> res) {
				handleDecompilerResult(res);
			}

			@Override
			public void onInvalidate(ClassHandle h, InvalidationType t) {
				SwingUtilities.invokeLater(() -> {
					if (t == InvalidationType.FULL) {
						EditorPanel.this.setDisplayMode(DisplayMode.IN_PROGRESS);
					}
				});
			}

			@Override
			public void onDeleted(ClassHandle h) {
				SwingUtilities.invokeLater(() -> EditorPanel.this.gui.closeEditor(EditorPanel.this));
			}
		});

		handle.getSource().thenAcceptAsync(this::handleDecompilerResult, SwingUtilities::invokeLater);

		this.classHandle = handle;
		this.listeners.forEach(l -> l.onClassHandleChanged(this, old, handle));
	}

	public void setup() {
		Themes.addListener(this.themeChangeListener);
	}

	public void destroy() {
		Themes.removeListener(this.themeChangeListener);
		this.classHandle.close();
	}

	private void redecompileClass() {
		if (this.classHandle != null) {
			this.classHandle.invalidate();
		}
	}

	private void handleDecompilerResult(Result<DecompiledClassSource, ClassHandleError> res) {
		if (res.isOk()) {
			this.setSource(res.unwrap());
		} else {
			this.displayError(res.unwrapErr());
		}

		this.nextReference = null;
	}

	public void displayError(ClassHandleError t) {
		this.setDisplayMode(DisplayMode.ERRORED);

		String str = switch (t.type) {
		case DECOMPILE -> "editor.decompile_error";
		case REMAP -> "editor.remap_error";
		};

		this.errorLabel.setText(I18n.translate(str));
		this.errorTextArea.setText(t.getStackTrace());
		this.errorTextArea.setCaretPosition(0);
	}

	public void setDisplayMode(DisplayMode mode) {
		if (this.mode == mode) {
			return;
		}

		this.ui.removeAll();

		switch (mode) {
		case INACTIVE:
			break;
		case IN_PROGRESS: {
			// make progress bar start from the left every time
			this.decompilingProgressBar.setIndeterminate(false);
			this.decompilingProgressBar.setIndeterminate(true);

			this.ui.setLayout(new GridBagLayout());
			GridBagConstraintsBuilder cb = GridBagConstraintsBuilder.create().insets(2);
			this.ui.add(this.decompilingLabel, cb.pos(0, 0).anchor(GridBagConstraints.SOUTH).build());
			this.ui.add(this.decompilingProgressBar, cb.pos(0, 1).anchor(GridBagConstraints.NORTH).build());
			break;
		}
		case SUCCESS: {
			this.ui.setLayout(new GridLayout(1, 1, 0, 0));
			this.ui.add(this.editorScrollPane);
			break;
		}
		case ERRORED: {
			this.ui.setLayout(new GridBagLayout());
			GridBagConstraintsBuilder cb = GridBagConstraintsBuilder.create().insets(2).weight(1.0, 0.0).anchor(GridBagConstraints.WEST);
			this.ui.add(this.errorLabel, cb.pos(0, 0).build());
			this.ui.add(new JSeparator(JSeparator.HORIZONTAL), cb.pos(0, 1).fill(GridBagConstraints.HORIZONTAL).build());
			this.ui.add(this.errorScrollPane, cb.pos(0, 2).weight(1.0, 1.0).fill(GridBagConstraints.BOTH).build());
			this.ui.add(this.retryButton, cb.pos(0, 3).weight(0.0, 0.0).anchor(GridBagConstraints.EAST).build());
			break;
		}
		}

		this.ui.validate();
		this.ui.repaint();
		this.mode = mode;
	}

	public void offsetEditorZoom(int zoomAmount) {
		int newResult = this.fontSize + zoomAmount;

		if (newResult > 8 && newResult < 72) {
			this.fontSize = newResult;
			this.editor.setFont(ScaleUtil.getFont(this.editor.getFont().getFontName(), Font.PLAIN, this.fontSize));
		}
	}

	public void resetEditorZoom() {
		this.fontSize = 12;
		this.editor.setFont(ScaleUtil.getFont(this.editor.getFont().getFontName(), Font.PLAIN, this.fontSize));
	}

	public void onCaretMove(int pos, boolean fromClick) {
		if (this.settingSource) {
			return;
		}

		if (this.controller.project == null) {
			return;
		}

		EntryRemapper mapper = this.controller.project.getMapper();
		Token token = getToken(pos);

		setCursorReference(getReference(token));

		Entry<?> referenceEntry = this.cursorReference != null ? this.cursorReference.entry : null;

		if (referenceEntry != null && this.shouldNavigateOnClick && fromClick) {
			this.shouldNavigateOnClick = false;
			Entry<?> navigationEntry = referenceEntry;

			if (this.cursorReference.context == null) {
				EntryResolver resolver = mapper.getObfResolver();
				navigationEntry = resolver.resolveFirstEntry(referenceEntry, ResolutionStrategy.RESOLVE_ROOT);
			}

			this.controller.navigateTo(navigationEntry);
		}
	}

	private void setCursorReference(EntryReference<Entry<?>, Entry<?>> ref) {
		this.cursorReference = ref;

		this.popupMenu.updateUiState();

		this.listeners.forEach(l -> l.onCursorReferenceChanged(this, ref));
	}

	public Token getToken(int pos) {
		if (this.source == null) {
			return null;
		}

		return this.source.getIndex().getReferenceToken(pos);
	}

	@Nullable
	public EntryReference<Entry<?>, Entry<?>> getReference(Token token) {
		if (this.source == null) {
			return null;
		}

		return this.source.getIndex().getReference(token);
	}

	public void setSource(DecompiledClassSource source) {
		this.setDisplayMode(DisplayMode.SUCCESS);

		if (source == null) {
			return;
		}

		try {
			this.settingSource = true;

			int newCaretPos = 0;

			if (this.source != null && this.source.getEntry().equals(source.getEntry())) {
				int caretPos = this.editor.getCaretPosition();

				if (this.source.getTokenStore().isCompatible(source.getTokenStore())) {
					newCaretPos = this.source.getTokenStore().mapPosition(source.getTokenStore(), caretPos);
				} else {
					// if the class is the same but the token stores aren't
					// compatible, then the user probably switched decompilers

					// check if there's a selected reference we can navigate to,
					// but only if there's none already queued up for being selected
					if (this.getCursorReference() != null && this.nextReference == null) {
						this.nextReference = this.getCursorReference();
					}

					// otherwise fall back to just using the same average
					// position in the file
					float scale = (float) source.toString().length() / this.source.toString().length();
					newCaretPos = (int) (caretPos * scale);
				}
			}

			this.source = source;
			this.editor.getHighlighter().removeAllHighlights();
			this.editor.setText(source.toString());

			// We don't care about the undo/redo history of the syntax pane, any change history would be stored separately
			if (this.editor.getDocument() instanceof SyntaxDocument syntaxDocument) {
				syntaxDocument.clearUndos();
			}

			if (this.source != null) {
				this.editor.setCaretPosition(newCaretPos);
			}

			addGutterMarkers(source.getIndex());
			setHighlightedTokens(source.getHighlightedTokens());
			setCursorReference(getReference(getToken(this.editor.getCaretPosition())));
		} finally {
			this.settingSource = false;
		}

		if (this.nextReference != null) {
			this.showReference0(this.nextReference);
			this.nextReference = null;
		}
	}

	private void addGutterMarkers(SourceIndex sourceIndex) {
		List<GuiService> services = this.gui.getController().enigma.getServices().get(GuiService.TYPE);

		if (services.isEmpty()) {
			return;
		}

		this.gutterPanel.clearMarkers();

		List<Pair<Entry<?>, Token>> declarationTokens = new ArrayList<>();

		for (Entry<?> declaration : sourceIndex.declarations()) {
			declarationTokens.add(new Pair<>(declaration, sourceIndex.getDeclarationToken(declaration)));
		}

		declarationTokens.sort(Comparator.comparing(pair -> pair.b));

		for (Pair<Entry<?>, Token> declaration : declarationTokens) {
			int lineNumber;

			try {
				lineNumber = ActionUtils.getLineNumber(this.editor, declaration.b.start);
			} catch (BadLocationException e) {
				continue;
			}

			for (GuiService service : services) {
				service.addGutterMarkers(this.gui.getController(), declaration.a, (icon, alignment) -> {
					GutterIcon button = new GutterIcon((EnigmaIconImpl) icon);
					this.gutterPanel.addMarker(lineNumber, alignment, button);
					return button;
				});
			}
		}

		this.editor.revalidate();
	}

	public void setHighlightedTokens(Map<RenamableTokenType, ? extends Collection<Token>> tokens) {
		// remove any old highlighters
		this.editor.getHighlighter().removeAllHighlights();

		if (this.boxHighlightPainters != null) {
			BoxHighlightPainter proposedPainter = this.boxHighlightPainters.get(RenamableTokenType.PROPOSED);

			for (RenamableTokenType type : tokens.keySet()) {
				BoxHighlightPainter painter = this.boxHighlightPainters.get(type);

				if (painter != null) {
					for (Token token : tokens.get(type)) {
						if(this.shouldIgnoreToken(token))
							continue;

						EntryReference<Entry<?>, Entry<?>> reference = this.getReference(token);
						BoxHighlightPainter tokenPainter;

						if (reference != null) {
							EditableType t = EditableType.fromEntry(reference.entry);
							boolean editable = t == null || this.gui.isEditable(t);
							tokenPainter = editable ? painter : proposedPainter;
						} else {
							tokenPainter = painter;
						}

						this.addHighlightedToken(token, tokenPainter);
					}
				}
			}
		}

		this.editor.validate();
		this.editor.repaint();
	}

	private void addHighlightedToken(Token token, HighlightPainter tokenPainter) {
		try {
			this.editor.getHighlighter().addHighlight(token.start, token.end, tokenPainter);
		} catch (BadLocationException ex) {
			throw new IllegalArgumentException(ex);
		}
	}

        public void redoHighlights() {
		this.setHighlightedTokens(this.source.getHighlightedTokens());
        }

	@Nullable
	public EntryReference<Entry<?>, Entry<?>> getCursorReference() {
		return this.cursorReference;
	}

	@Nullable
	public Entry<?> getCursorDeclaration() {
		int pos = this.editor.getCaretPosition();
		Token token = getToken(pos);

		if (token == null) {
			return null;
		}

		return this.source.getIndex().getDeclaration(token);
	}

	public void showReference(EntryReference<Entry<?>, Entry<?>> reference) {
		if (this.mode == DisplayMode.SUCCESS) {
			showReference0(reference);
		} else if (this.mode != DisplayMode.ERRORED) {
			this.nextReference = reference;
		}
	}

	/**
	 * Navigates to the reference without modifying history. Assumes the class is loaded.
	 *
	 * @param reference
	 */
	private void showReference0(EntryReference<Entry<?>, Entry<?>> reference) {
		if (this.source == null) {
			return;
		}

		if (reference == null) {
			return;
		}

		List<Token> tokens = this.controller.getTokensForReference(this.source, reference);

		if (tokens.isEmpty()) {
			// DEBUG
			System.err.println(String.format("WARNING: no tokens found for %s in %s", reference, this.classHandle.getRef()));
		} else {
			this.gui.showTokens(this, tokens);
		}
	}

	/**
	 * Navigate to the next obfuscated token that can be renamed.
	 *
	 * <p>If the tokens are damaged, then this method should not be called
	 * synchronously. Instead, the call should be wrapped in a
	 * {@link SwingUtilities#invokeLater(Runnable)}. Failing to do so
	 * will induce invalid token highlighting regions.
	 */
	public void navigateToNextObfuscatedToken() {
		int caretPos = this.getEditor().getCaretPosition();
		Token token = this.getToken(this.getEditor().getCaretPosition());
		NavigableSet<Token> obfuscatedTokens = this.getSource().getTokenStore().getByType().get(RenamableTokenType.OBFUSCATED);
		Token next;

		if (token == null) {
			next = obfuscatedTokens.higher(new Token(caretPos, caretPos, null));
		} else {
			next = obfuscatedTokens.higher(token);
		}

                while(shouldIgnoreToken(next)) {
			next = obfuscatedTokens.higher(next);
		}

		if (next == null) {
			// Wrap to start of document
			next = obfuscatedTokens.pollFirst();
		}

		if (next != null) {
			this.navigateToToken(next);
		}
	}

	//  If the token should be ignored either when navigating to it or when
	// highlight boxes are being generated
	private boolean shouldIgnoreToken(Token token) {
		if(!this.gui.isIgnoringParams() || token == null)
			return false;

		EntryReference ref = getReference(token);
		if(ref == null)
			return false;

		return ref.entry instanceof LocalVariableEntry;
	}

	public void navigateToToken(Token token) {
		if (token == null) {
			throw new IllegalArgumentException("Token cannot be null!");
		}

		navigateToToken(token, SelectionHighlightPainter.INSTANCE);
	}

	private void navigateToToken(Token token, HighlightPainter highlightPainter) {
		// set the caret position to the token
		Document document = this.editor.getDocument();
		int clampedPosition = Math.min(Math.max(token.start, 0), document.getLength());

		this.editor.setCaretPosition(clampedPosition);
		this.editor.grabFocus();

		try {
			// make sure the token is visible in the scroll window
			Rectangle start = this.editor.modelToView(token.start);
			Rectangle end = this.editor.modelToView(token.end);

			if (start == null || end == null) {
				return;
			}

			Rectangle show = start.union(end);
			show.grow(start.width * 10, start.height * 6);
			SwingUtilities.invokeLater(() -> this.editor.scrollRectToVisible(show));
		} catch (BadLocationException ex) {
			if (!this.settingSource) {
				throw new RuntimeException(ex);
			} else {
				return;
			}
		}

		// highlight the token momentarily
		Timer timer = new Timer(200, new ActionListener() {
			private int counter = 0;
			private Object highlight = null;

			@Override
			public void actionPerformed(ActionEvent event) {
				if (this.counter % 2 == 0) {
					try {
						this.highlight = EditorPanel.this.editor.getHighlighter().addHighlight(token.start, token.end, highlightPainter);
					} catch (BadLocationException ex) {
						// don't care
					}
				} else if (this.highlight != null) {
					EditorPanel.this.editor.getHighlighter().removeHighlight(this.highlight);
				}

				if (this.counter++ > 6) {
					Timer timer = (Timer) event.getSource();
					timer.stop();
				}
			}
		});
		timer.start();
	}

	public void addListener(EditorActionListener listener) {
		this.listeners.add(listener);
	}

	public void removeListener(EditorActionListener listener) {
		this.listeners.remove(listener);
	}

	public JPanel getUi() {
		return this.ui;
	}

	public JEditorPane getEditor() {
		return this.editor;
	}

	public DecompiledClassSource getSource() {
		return this.source;
	}

	public ClassHandle getClassHandle() {
		return this.classHandle;
	}

	public String getFileName() {
		ClassEntry classEntry = this.classHandle.getDeobfRef() != null ? this.classHandle.getDeobfRef() : this.classHandle.getRef();
		return classEntry.getSimpleName();
	}

	public void retranslateUi() {
		this.popupMenu.retranslateUi();
	}

	private enum DisplayMode {
		INACTIVE,
		IN_PROGRESS,
		SUCCESS,
		ERRORED,
	}
}
